package su.afk.kemonos.vault.drive

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.TreeMap

/** Where [UploadBudget] keeps its hours between runs of the app. */
interface BudgetStore {
    fun load(): Map<Long, Long>
    fun save(hours: Map<Long, Long>)
}

/**
 * The bytes sent to Drive over the last day, by hour, so the app stays under
 * Drive's 750 GB a day per account: a file starts only if it still fits
 * under [cap] (700 GB, the rest left for the person's other uploads), else
 * the uploads wait until enough of the oldest hour has gone.
 *
 * Bytes count until a whole day after the end of their hour (never less than
 * a day), and a file counts in full when it starts: the count is never below
 * what Drive counts.
 */
class UploadBudget(
    private val store: BudgetStore,
    val cap: Long = DAILY_CAP,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val hours = TreeMap<Long, Long>(store.load())

    /** Bytes in the last day. */
    @Synchronized
    fun used(): Long {
        prune()
        return hours.values.sum()
    }

    /**
     * Counts [bytes] as sent now, or throws: [DriveLimitReached] (with when
     * enough is free) when they would go over [cap]; [DriveRefusal] when they
     * never could.
     */
    @Synchronized
    fun reserve(bytes: Long) {
        if (bytes > cap) throw DriveRefusal("one file is larger than a day's uploads")
        prune()
        val used = hours.values.sum()
        if (used + bytes > cap) throw DriveLimitReached(LimitKind.DAILY_UPLOAD, freeAt(used, bytes))
        val hour = now() / HOUR
        hours[hour] = (hours[hour] ?: 0L) + bytes
        store.save(hours)
    }

    /** Bytes of a file that never went (a failed upload): taken off the newest hours. */
    @Synchronized
    fun refund(bytes: Long) {
        var left = bytes
        while (left > 0 && hours.isNotEmpty()) {
            val (hour, sent) = hours.lastEntry()!!.let { it.key to it.value }
            if (sent > left) {
                hours[hour] = sent - left
                left = 0
            } else {
                hours.remove(hour)
                left -= sent
            }
        }
        store.save(hours)
    }

    private fun freeAt(used: Long, bytes: Long): Long {
        var left = used
        for ((hour, sent) in hours) {
            left -= sent
            if (left + bytes <= cap) return (hour + KEPT_HOURS) * HOUR
        }
        return now() + HOUR
    }

    private fun prune() {
        val oldest = now() / HOUR - (KEPT_HOURS - 1)
        if (hours.isNotEmpty() && hours.firstKey() < oldest) {
            hours.headMap(oldest).clear()
            store.save(hours)
        }
    }

    companion object {
        /** Drive takes 750 GB a day from an account; the app sends at most this. */
        const val DAILY_CAP = 700L * 1000 * 1000 * 1000
        const val HOUR = 60 * 60_000L

        /** An hour's bytes count for this many hours from its start: a day after its end. */
        private const val KEPT_HOURS = 25L
    }
}

/** What Drive says of the account's room (about.get). [limit] null: no limit. */
data class DriveRoom(val limit: Long?, val usage: Long, val maxUploadSize: Long?)

/**
 * Keeps uploads inside the account's storage: a file starts only if it fits
 * with room to spare ([margin]: at least 512 MiB, or 0.5 % of the account,
 * so mail and the person's other files still have room). Drive is asked
 * again every few minutes; between those, what went up since is added here.
 */
class StorageRoom(
    private val read: suspend () -> DriveRoom,
    private val now: () -> Long = System::currentTimeMillis,
    private val minMargin: Long = MIN_MARGIN,
    private val refreshMs: Long = REFRESH_MS,
    private val refreshBytes: Long = REFRESH_BYTES,
) {
    private val lock = Mutex()
    /** One question to Drive at a time: the others wait for its answer instead of going ahead unchecked or asking again. */
    private val readLock = Mutex()
    private var known: DriveRoom? = null
    private var readAt = Long.MIN_VALUE / 2
    /** Bytes that went up since Drive was asked, and bytes going up now. */
    private var doneSince = 0L
    private var going = 0L

    fun margin(limit: Long): Long = maxOf(minMargin, limit / 200)

    /**
     * Holds room for [bytes], or throws: [DriveLimitReached] when the account
     * is (nearly) full, [DriveRefusal] when Drive takes no file this large.
     */
    suspend fun reserve(bytes: Long) {
        if (bytes > MAX_FILE) throw DriveRefusal("larger than Drive's largest file")
        /**
         * Drive is asked outside the lock: its answer (with retries) can take
         * minutes, and every [done] and [release] (also those of a stopped
         * pass) would wait behind it.
         */
        readLock.withLock {
            val asked = lock.withLock {
                if (now() - readAt > refreshMs || doneSince > refreshBytes) {
                    readAt = now()
                    doneSince
                } else {
                    null
                }
            }
            if (asked != null) {
                val fresh = try {
                    read()
                } catch (cancelled: CancellationException) {
                    /** Stopped before Drive answered: the next reserve asks again. */
                    lock.withLock { readAt = Long.MIN_VALUE / 2 }
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (fresh != null) lock.withLock {
                    known = fresh
                    /** What went up while Drive was asked is not in its answer yet. */
                    doneSince = (doneSince - asked).coerceAtLeast(0)
                }
            }
        }
        lock.withLock { fits(bytes) }
    }

    private fun fits(bytes: Long) {
        val room = known
        room?.maxUploadSize?.let { if (it in 1 until bytes) throw DriveRefusal("larger than Drive takes in one file") }
        val limit = room?.limit
        if (room != null && limit != null && room.usage + doneSince + going + bytes + margin(limit) > limit) {
            throw DriveLimitReached(LimitKind.STORAGE, now() + RETRY_MS)
        }
        going += bytes
    }

    /** The file of [bytes] is on Drive. */
    suspend fun done(bytes: Long) = lock.withLock {
        going -= bytes
        doneSince += bytes
    }

    /** The file of [bytes] did not go up. */
    suspend fun release(bytes: Long) = lock.withLock { going -= bytes }

    /** Ask Drive again next time (it said the account is full). */
    suspend fun forget() = lock.withLock { readAt = Long.MIN_VALUE / 2 }

    companion object {
        const val MIN_MARGIN = 512L * 1024 * 1024
        const val REFRESH_MS = 5 * 60_000L
        const val REFRESH_BYTES = 1024L * 1024 * 1024

        /** Drive's largest file: 5 TB. */
        const val MAX_FILE = 5L * 1000 * 1000 * 1000 * 1000

        /** A full account is looked at again after this long. */
        const val RETRY_MS = 15 * 60_000L
    }
}

/** Limits of Drive's folders that the vault's paths keep inside. */
object DriveShape {
    /** Drive: at most 500,000 items in one folder; the app puts no file in a folder that has this many. */
    const val FOLDER_ITEMS = 490_000

    /** Drive: at most 100 levels of folders; the vault folder is one, and its paths get at most this many more. */
    const val MAX_FOLDERS = 90

    /**
     * [segments] (folders, then the file name) with no more than [max]
     * folders: the deeper ones are joined into the last allowed folder's
     * name, so nothing is lost and Drive's depth is never reached.
     */
    fun fitDepth(segments: List<String>, max: Int = MAX_FOLDERS): List<String> {
        val folders = segments.dropLast(1)
        if (folders.size <= max) return segments
        return folders.take(max - 1) + folders.drop(max - 1).joinToString(" › ") + segments.last()
    }
}
