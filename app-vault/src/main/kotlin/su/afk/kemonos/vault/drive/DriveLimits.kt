package su.afk.kemonos.vault.drive

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

/** Time for [DriveLimits]: the real one, or one a test moves. */
interface LimitClock {
    fun now(): Long
    suspend fun sleep(ms: Long)

    object Real : LimitClock {
        override fun now(): Long = System.currentTimeMillis()
        override suspend fun sleep(ms: Long) = delay(ms)
    }
}

/**
 * What one request to Drive costs: [units] are Drive's quota units (its
 * published price per kind of request), [writes] whether it is a write or
 * insert (those have their own, slower pace).
 */
enum class DriveCall(val units: Int, val writes: Boolean) {
    /** files.get, about.get, files.generateIds. */
    READ(5, false),

    /** files.list. */
    LIST(100, false),

    /** files.create (a folder, a small file, the start of a resumable upload), files.update, trash. */
    WRITE(50, true),

    /** A request to a resumable session (content, or how far it got): Drive names no price, so it counts as an edit. */
    UPLOAD(50, false),

    /** File content (alt=media), whole or a range. */
    DOWNLOAD(200, false),
}

/** Which limit the app keeps away from. */
enum class LimitKind {
    /** The bytes a day an account may upload (750 GB). */
    DAILY_UPLOAD,

    /** The account's storage. */
    STORAGE,

    /** The project's requests for the day (Drive said so). */
    API_DAILY,

    /** The bytes a day the project may download. */
    DAILY_DOWNLOAD,

    /** Drive kept saying "too fast" even at a slow pace. */
    BUSY,
}

/** The app holds back before a Drive limit ([kind]); it goes on at [until] (ms since 1970). */
class DriveLimitReached(val kind: LimitKind, val until: Long, message: String = kind.name) : IOException(message)

/** Drive cannot take this one file (too large, folder full): the others go on. */
class DriveRefusal(message: String) : IOException(message)

/**
 * [rate] a second, up to [capacity] saved up. Not a queue: [wait] says how
 * long until [cost] is there, [take] spends it.
 */
class TokenBucket(rate: Double, val capacity: Double, now: Long) {
    private var rate = rate
    private var tokens = capacity
    private var at = now

    @Synchronized
    fun wait(cost: Double, now: Long): Long {
        refill(now)
        val need = cost.coerceAtMost(capacity)
        return if (tokens >= need) 0 else ceil((need - tokens) * 1000.0 / rate).toLong().coerceAtLeast(1)
    }

    @Synchronized
    fun take(cost: Double, now: Long) {
        refill(now)
        tokens -= cost.coerceAtMost(capacity)
    }

    @Synchronized
    fun setRate(next: Double, now: Long) {
        refill(now)
        rate = next
    }

    @Synchronized
    fun rate(): Double = rate

    private fun refill(now: Long) {
        if (now > at) {
            tokens = (tokens + (now - at) * rate / 1000.0).coerceAtMost(capacity)
            at = now
        }
    }
}

/**
 * Keeps every request to Drive inside Drive's limits, with room to spare,
 * so the app is never told "too fast": each request waits here for its turn
 * first ([acquire]).
 *
 * Three paces at once, each well under what Drive allows:
 * - quota units ([DriveCall.units]): Drive allows 325,000 a minute per
 *   user; here at most 2,000 a second with 10,000 saved up, so at most
 *   130,000 in any minute (40 %: a second phone on the same account still
 *   fits);
 * - requests: Google's older figure is 20,000 calls per 100 seconds per
 *   user; here at most 80 a second with 200 saved up (8,200 per 100 s);
 * - writes and inserts (a new file or folder, a change, the trash): Google
 *   asks not to go over 3 a second sustained, per account, and that limit
 *   cannot be raised; here 2 a second with 4 saved up, so never more than 3
 *   a second over any 4 seconds or longer.
 *
 * Should Drive still say "too fast" (another app on the account, a limit
 * Google does not publish), [throttled] makes every request wait the pause
 * Google asks for (exponential, with jitter) and halves the pace; it comes
 * back by a quarter a minute, never above the pace above.
 *
 * Downloads also count against the project's bytes a day (1 TiB, reset at
 * midnight Pacific time): the app stops at 900 GiB ([checkDownload]).
 */
class DriveLimits(
    private val clock: LimitClock = LimitClock.Real,
    private val unitsPerSecond: Double = UNITS_PER_SECOND,
    unitsBurst: Double = UNITS_BURST,
    private val callsPerSecond: Double = CALLS_PER_SECOND,
    callsBurst: Double = CALLS_BURST,
    private val writesPerSecond: Double = WRITES_PER_SECOND,
    writesBurst: Double = WRITES_BURST,
    private val downloadPerDay: Long = DOWNLOAD_PER_DAY,
    private val recoverMs: Long = RECOVER_MS,
    /** false: no waiting at all (only to measure the earlier way in tests). */
    private val enforced: Boolean = true,
) {
    private val units = TokenBucket(unitsPerSecond, unitsBurst, clock.now())
    private val calls = TokenBucket(callsPerSecond, callsBurst, clock.now())
    private val writes = TokenBucket(writesPerSecond, writesBurst, clock.now())

    /** Writes wait for each other here, so a read never waits behind a write's turn. */
    private val writeTurn = Mutex()
    private val turn = Mutex()

    @Volatile private var pausedUntil = 0L
    private var speed = 1.0
    private var lastThrottle = Long.MIN_VALUE / 2
    private var lastHalving = Long.MIN_VALUE / 2
    private var lastStep = Long.MIN_VALUE / 2

    private var downloadDay: LocalDate? = null
    private var downloadBytes = 0L

    /** Times Drive said "too fast" (for tests and the screen). */
    val throttles = AtomicInteger()

    /** Waits until [call] may go to Drive. */
    suspend fun acquire(call: DriveCall) {
        if (!enforced) return
        if (call.writes) writeTurn.withLock { waitFor(writes, 1.0, null, 0.0) }
        turn.withLock { waitFor(calls, 1.0, units, call.units.toDouble()) }
    }

    private suspend fun waitFor(first: TokenBucket, firstCost: Double, second: TokenBucket?, secondCost: Double) {
        while (true) {
            val now = clock.now()
            recover(now)
            val wait = maxOf(pausedUntil - now, first.wait(firstCost, now), second?.wait(secondCost, now) ?: 0)
            if (wait <= 0) {
                first.take(firstCost, now)
                second?.take(secondCost, now)
                return
            }
            clock.sleep(wait)
        }
    }

    /**
     * Drive said "too fast": nothing goes to Drive for [pauseMs], and the
     * pace halves (once for answers that arrive together).
     */
    fun throttled(pauseMs: Long) {
        throttles.incrementAndGet()
        if (!enforced) return
        synchronized(this) {
            val now = clock.now()
            pausedUntil = maxOf(pausedUntil, now + pauseMs)
            lastThrottle = now
            if (now - lastHalving >= HALVING_GROUP_MS) {
                lastHalving = now
                speed = (speed / 2).coerceAtLeast(MIN_SPEED)
                apply(now)
            }
        }
    }

    /** The pace as a share of the full one (1.0: full). */
    fun speed(): Double = synchronized(this) { speed }

    /** How long requests still wait after a "too fast" (0: none). */
    fun pausedFor(): Long = (pausedUntil - clock.now()).coerceAtLeast(0)

    private fun recover(now: Long) = synchronized(this) {
        if (speed < 1.0 && now - lastThrottle >= recoverMs && now - lastStep >= recoverMs) {
            lastStep = now
            speed = (speed * 1.25).coerceAtMost(1.0)
            apply(now)
        }
    }

    private fun apply(now: Long) {
        units.setRate(unitsPerSecond * speed, now)
        calls.setRate(callsPerSecond * speed, now)
        writes.setRate(writesPerSecond * speed, now)
    }

    /** Throws [DriveLimitReached] when today's downloads (Pacific time) reached the app's share. */
    fun checkDownload() {
        if (!enforced) return
        synchronized(this) {
            val now = clock.now()
            rollDay(now)
            if (downloadBytes >= downloadPerDay) throw DriveLimitReached(LimitKind.DAILY_DOWNLOAD, nextPacificMidnight(now))
        }
    }

    fun downloaded(bytes: Long) = synchronized(this) {
        rollDay(clock.now())
        downloadBytes += bytes
    }

    private fun rollDay(now: Long) {
        val day = Instant.ofEpochMilli(now).atZone(PACIFIC).toLocalDate()
        if (day != downloadDay) {
            downloadDay = day
            downloadBytes = 0
        }
    }

    companion object {
        const val UNITS_PER_SECOND = 2_000.0
        const val UNITS_BURST = 10_000.0
        const val CALLS_PER_SECOND = 80.0
        const val CALLS_BURST = 200.0
        const val WRITES_PER_SECOND = 2.0
        const val WRITES_BURST = 4.0

        /** 1 TiB a day is the project's; the app stops at 900 GiB. */
        const val DOWNLOAD_PER_DAY = 900L * 1024 * 1024 * 1024
        const val RECOVER_MS = 60_000L
        private const val HALVING_GROUP_MS = 2_000L
        private const val MIN_SPEED = 1.0 / 16

        /** Google's longest pause between tries. */
        const val MAX_BACKOFF_MS = 64_000L

        private val PACIFIC: ZoneId = ZoneId.of("America/Los_Angeles")

        /** No pace at all: how the app sent before (only for tests). */
        fun unenforced() = DriveLimits(enforced = false)

        /** The next midnight in Pacific time, when Drive's daily quotas start again. */
        fun nextPacificMidnight(now: Long): Long =
            Instant.ofEpochMilli(now).atZone(PACIFIC).toLocalDate().plusDays(1).atStartOfDay(PACIFIC).toInstant().toEpochMilli()

        /** Google's pause before try [attempt] (0 first): 2^n seconds plus up to a second, at most [MAX_BACKOFF_MS]. */
        fun backoff(attempt: Int, jitterMs: Long): Long =
            ((1_000L shl attempt.coerceIn(0, 6)) + jitterMs.coerceIn(0, 1_000)).coerceAtMost(MAX_BACKOFF_MS)
    }
}
