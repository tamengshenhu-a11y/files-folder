package su.afk.kemonos.vault.store

import android.content.Context
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.crypto.FileByteSource
import su.afk.kemonos.vault.crypto.VaultFormat
import su.afk.kemonos.vault.crypto.VaultFormatException
import su.afk.kemonos.vault.crypto.VaultHead
import su.afk.kemonos.vault.crypto.VaultPack
import su.afk.kemonos.vault.crypto.VaultReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Copies of vault files on the phone — still encrypted.
 *
 * To show a picture or play a video, its encrypted bytes are fetched from Drive
 * once and kept here, up to a size limit (oldest used go first). They are
 * decrypted only in memory, piece by piece, as they are read; no plain copy is
 * written for viewing. The heads (meta and small picture) are kept apart, for
 * the lists.
 *
 * Unpacking and the layer editor need a real file: [materialize] writes one in
 * the app's private storage for as long as the work takes ([VaultWork]).
 *
 * A member of a pack of small files ([VaultPack]) is kept like a file of its
 * own: its head and its content are read from the pack (ranges of it), and
 * the heads of a whole pack come in one read, since its members share a
 * folder and are shown together.
 */
@Singleton
class VaultCache @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val session: VaultSession,
    private val index: VaultIndex,
) {
    private val filesDir = File(context.cacheDir, "vault-files").apply { mkdirs() }
    private val headsDir = File(context.cacheDir, "vault-heads").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("vault_cache", Context.MODE_PRIVATE)

    /**
     * Heads in memory, counted in bytes (mostly their small pictures), not
     * in files: a folder of large pictures and one of tiny ones both stay
     * within the same memory, and that much is kept however many there are.
     */
    private val heads = object : LruCache<String, VaultHead>(HEAD_MEMORY) {
        override fun sizeOf(key: String, value: VaultHead): Int = HEAD_OVERHEAD + (value.thumbnail?.size ?: 0)
    }

    /** Bytes on disk, counted once and kept up to date: no folder is listed for each fetch, however many files are kept. */
    private val filesTally = Tally(filesDir) { !it.name.endsWith(".part") }
    private val headsTally = Tally(headsDir) { true }

    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var prefetchJob: Job? = null
    /** Locks by id, taken out again when no one holds them, so the maps stay small however long the app runs. */
    private val headLocks = Locks()
    private val fileLocks = Locks()

    /** Bytes of a file being fetched now, by Drive id, for progress. */
    private val _fetching = MutableStateFlow<Map<String, Pair<Long, Long>>>(emptyMap())
    val fetching: StateFlow<Map<String, Pair<Long, Long>>> = _fetching.asStateFlow()

    var limitBytes: Long
        get() = prefs.getLong(KEY_LIMIT, DEFAULT_LIMIT)
        set(value) {
            prefs.edit().putLong(KEY_LIMIT, value).apply()
            trim()
        }

    init {
        session.onKeyChanged {
            if (session.key() == null) {
                /** Decrypted heads leave memory at once; deleting the files (up to the cache limit) runs off the main thread. */
                prefetchJob?.cancel()
                heads.evictAll()
                prefetchScope.launch { if (session.key() == null) clear() }
            }
        }
    }

    /** Meta and small picture of a file: from memory, from disk, or the first bytes from Drive. */
    suspend fun head(id: String): VaultHead? {
        heads.get(id)?.let { return it }
        val key = session.key() ?: return null
        /** The members of a pack wait for one read of all their heads. */
        val lockId = VaultPack.splitId(id)?.first ?: id
        return headLocks.with(lockId) {
            heads.get(id)?.let { return@with it }
            withContext(Dispatchers.IO) {
                val bytes = headBytes(id) ?: return@withContext null
                runCatching { VaultHead.parse(bytes, key) }.getOrNull()?.also {
                    /** Locked meanwhile: a decrypted head must not come back into memory. */
                    if (session.key() === key) heads.put(id, it)
                }
            }
        }
    }

    /**
     * Keeps the heads of a pack just sent ([heads] in member order), so its
     * pictures show with no read from Drive.
     */
    fun putHeads(packId: String, heads: List<ByteArray>) {
        heads.forEachIndexed { i, bytes -> keepHead(File(headsDir, VaultPack.memberId(packId, i)), bytes) }
        trimHeads()
    }

    /** Writes a head to disk and counts it. */
    private fun keepHead(file: File, bytes: ByteArray) {
        val before = if (file.isFile) file.length() else 0L
        if (runCatching { file.writeBytes(bytes) }.isSuccess) headsTally.add(bytes.size - before)
    }

    /**
     * The heads of [ids] (in this order: the first are shown first) fetched
     * to disk ahead, a few at a time, so the list's pictures are there before
     * they are scrolled to. Members of one pack come in one read. A new call
     * replaces the one before (the person opened another folder).
     */
    fun prefetchHeads(ids: List<String>) {
        prefetchJob?.cancel()
        if (session.key() == null || ids.isEmpty()) return
        prefetchJob = prefetchScope.launch {
            val queue = java.util.concurrent.ConcurrentLinkedQueue(ids.take(PREFETCH_MAX).distinct())
            coroutineScope {
                repeat(PREFETCH_PARALLEL) {
                    launch {
                        while (isActive) {
                            val id = queue.poll() ?: break
                            runCatching { warm(id) }
                        }
                    }
                }
            }
        }
    }

    /** [id]'s head on disk (not in memory: a long folder would push out what is on the screen). */
    private suspend fun warm(id: String) {
        if (heads.get(id) != null || File(headsDir, id).isFile) return
        val lockId = VaultPack.splitId(id)?.first ?: id
        headLocks.with(lockId) {
            if (!File(headsDir, id).isFile) headBytes(id)
        }
    }

    @Volatile private var headsTrimmedAt = 0L

    /**
     * Heads kept on disk stay under [HEADS_LIMIT] (oldest written go first):
     * a whole pack's come at once, so without this they would only grow.
     * Looked at most once a minute.
     */
    private fun trimHeads() {
        /** The count says whether there is anything to do: the folder is listed only then. */
        if (headsTally.total() <= HEADS_LIMIT) return
        val now = System.currentTimeMillis()
        if (now - headsTrimmedAt < 60_000) return
        headsTrimmedAt = now
        val files = headsDir.listFiles().orEmpty().filter { it.isFile }
        var total = files.sumOf { it.length() }
        headsTally.set(total)
        if (total <= HEADS_LIMIT) return
        files.sortedBy { it.lastModified() }.forEach { file ->
            if (total <= HEADS_LIMIT * 3 / 4) return
            val length = file.length()
            if (file.delete()) {
                total -= length
                headsTally.add(-length)
            }
        }
    }

    private suspend fun headBytes(id: String): ByteArray? {
        val onDisk = File(headsDir, id)
        if (onDisk.isFile) return onDisk.readBytes()
        val local = File(filesDir, id)
        VaultPack.splitId(id)?.let { (packId, member) -> if (!local.isFile) return packHead(packId, member) }
        val bytes = if (local.isFile) {
            FileByteSource(local).use { src ->
                val start = ByteArray(VaultFormat.HEADER_SIZE).also { src.readFully(0, it, 0, it.size) }
                val need = VaultHead.lengthNeeded(start)
                ByteArray(need).also { src.readFully(0, it, 0, need) }
            }
        } else {
            val first = runCatching { session.api.readRange(id, 0, VaultHead.FIRST_READ.toLong() - 1) }.getOrNull() ?: return null
            if (first.size < VaultFormat.HEADER_SIZE) return null
            val need = runCatching { VaultHead.lengthNeeded(first) }.getOrNull() ?: return null
            if (first.size >= need) first.copyOf(need)
            else runCatching { session.api.readRange(id, 0, need.toLong() - 1) }.getOrNull() ?: return null
        }
        keepHead(onDisk, bytes)
        trimHeads()
        return bytes
    }

    /**
     * Head [member] of pack [packId]: the heads of the whole pack in one read
     * (one request for every picture of the folder's pack), kept on disk.
     */
    private suspend fun packHead(packId: String, member: Int): ByteArray? {
        val pack = index.pack(packId)?.directory ?: return null
        if (member !in 0 until pack.size) return null
        val start = pack.headsStart
        val end = pack.contentsStart
        if (end - start > HEADS_READ_MAX) {
            val from = pack.headStart(member)
            return runCatching { session.api.readRange(packId, from, from + pack.members[member].headLength - 1) }.getOrNull()
                ?.also { keepHead(File(headsDir, VaultPack.memberId(packId, member)), it) }
        }
        val all = runCatching { session.api.readRange(packId, start, end - 1) }.getOrNull() ?: return null
        if (all.size.toLong() != end - start) return null
        var mine: ByteArray? = null
        for (i in 0 until pack.size) {
            val at = (pack.headStart(i) - start).toInt()
            val bytes = all.copyOfRange(at, at + pack.members[i].headLength)
            if (i == member) mine = bytes
            val file = File(headsDir, VaultPack.memberId(packId, i))
            if (!file.isFile) keepHead(file, bytes)
        }
        trimHeads()
        return mine
    }

    fun thumbnailCached(id: String): ByteArray? = heads.get(id)?.thumbnail

    suspend fun thumbnail(id: String): ByteArray? = head(id)?.thumbnail

    fun isLocal(id: String): Boolean = File(filesDir, id).isFile

    /**
     * The whole encrypted file on the phone, fetched from Drive if needed.
     * A cut-off fetch continues where it stopped.
     */
    suspend fun local(id: String, progress: (done: Long, total: Long) -> Unit = { _, _ -> }): File =
        fileLocks.with(id) {
            val target = File(filesDir, id)
            if (target.isFile) {
                target.setLastModified(System.currentTimeMillis())
                return@with target
            }
            withContext(Dispatchers.IO) {
                val part = File(filesDir, "$id.part")
                try {
                    val member = VaultPack.splitId(id)
                    val total = if (member != null) fetchMember(id, member.first, member.second, part, progress)
                    else fetchFile(id, part, progress)
                    if (total >= 0 && part.length() != total) throw IOException("download incomplete")
                } finally {
                    _fetching.update { it - id }
                }
                if (!part.renameTo(target)) throw IOException("cannot keep the download")
                filesTally.add(target.length())
                trim(keep = id)
                target
            }
        }

    /** A file of its own into [part], going on from a cut-off copy; its size. */
    private suspend fun fetchFile(id: String, part: File, progress: (Long, Long) -> Unit): Long {
        val total = session.api.get(id).bytes
        val from = if (part.isFile && part.length() < total) part.length() else 0L
        if (from == 0L) part.delete()
        val shown = Shown()
        FileOutputStream(part, from > 0).use { out ->
            session.api.download(id, out, from) { done -> fetched(id, done, total, progress, shown) }
        }
        return total
    }

    /**
     * Member [member] of pack [packId] into [part] as a vault file of its
     * own: its head, then its content (a range of the pack). Its size.
     */
    private suspend fun fetchMember(id: String, packId: String, member: Int, part: File, progress: (Long, Long) -> Unit): Long {
        val pack = index.pack(packId)?.directory ?: throw IOException("pack not known: refresh the vault")
        if (member !in 0 until pack.size) throw IOException("no such member")
        val head = headBytes(id) ?: throw IOException("cannot read the pack")
        val headLength = pack.members[member].headLength
        if (head.size != headLength) throw IOException("pack head length")
        val total = pack.memberLength(member)
        val have = if (part.isFile) part.length() else 0L
        val from = if (have in headLength.toLong() until total) have else 0L
        val shown = Shown()
        FileOutputStream(part, from > 0).use { out ->
            if (from == 0L) out.write(head)
            val start = pack.contentStart(member)
            val offset = start - headLength
            val already = maxOf(from, headLength.toLong())
            session.api.download(packId, out, start + (already - headLength), start + pack.contentLength(member)) { done ->
                fetched(id, done - offset, total, progress, shown)
            }
        }
        return total
    }

    /** Progress of a fetch: to the caller every time, to the screens at most every [PROGRESS_MS] (a list redraws for each). */
    private fun fetched(id: String, done: Long, total: Long, progress: (Long, Long) -> Unit, shown: Shown) {
        progress(done, total)
        val now = System.currentTimeMillis()
        if (now - shown.at >= PROGRESS_MS || done >= total) {
            shown.at = now
            _fetching.update { it + (id to (done to total)) }
        }
    }

    private class Shown {
        var at = 0L
    }

    /** Reads a file of the vault (fetching it first). Close it after use. */
    suspend fun reader(id: String, progress: (Long, Long) -> Unit = { _, _ -> }): VaultReader {
        val key = session.key() ?: throw IOException("vault locked")
        val file = local(id, progress)
        var made: VaultReader? = null
        return try {
            withContext(Dispatchers.IO) {
                try {
                    VaultReader(FileByteSource(file), key).also { made = it }
                } catch (damaged: Exception) {
                    /** A damaged copy would fail every time: the next open fetches it from Drive again. */
                    if (damaged is VaultFormatException || damaged is javax.crypto.AEADBadTagException) forget(id)
                    throw damaged
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            /** The caller left (a fast scroll): withContext drops the reader on the way back, so it is closed here. */
            made?.let { runCatching { it.close() } }
            throw cancelled
        }
    }

    /** A reader only if the encrypted copy is here already (no network). */
    fun readerIfLocal(id: String): VaultReader? {
        val key = session.key() ?: return null
        val file = File(filesDir, id).takeIf { it.isFile } ?: return null
        return try {
            VaultReader(FileByteSource(file), key)
        } catch (damaged: Exception) {
            if (damaged is VaultFormatException || damaged is javax.crypto.AEADBadTagException) forget(id)
            null
        }
    }

    /** A plain copy in [into], for work that needs a real file. The caller deletes it. */
    suspend fun materialize(id: String, into: File, progress: (Long, Long) -> Unit = { _, _ -> }): File {
        reader(id, progress).use { reader ->
            return withContext(Dispatchers.IO) {
                into.parentFile?.mkdirs()
                into.outputStream().buffered(1 shl 16).use { reader.decryptTo(it) }
                if (reader.meta.modified > 0) into.setLastModified(reader.meta.modified)
                into
            }
        }
    }

    fun usedBytes(): Long = filesTally.total() + headsTally.total()

    /**
     * The limit in effect: the one chosen, but never so much that the phone
     * is left with less than [KEEP_FREE] (a larger cache must not fill it).
     */
    private fun effectiveLimit(used: Long): Long {
        val free = runCatching { filesDir.usableSpace }.getOrDefault(Long.MAX_VALUE / 4)
        return minOf(limitBytes, maxOf(MIN_LIMIT, used + free - KEEP_FREE))
    }

    /** Oldest used copies go until the rest fit under the limit (a little under: not again at the next fetch). */
    fun trim(keep: String? = null) {
        val counted = filesTally.total()
        val limit = effectiveLimit(counted)
        if (counted <= limit) return
        val files = filesDir.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") }
        var total = files.sumOf { it.length() }
        filesTally.set(total)
        if (total <= limit) return
        val goal = limit - limit / 20
        files.filter { it.name != keep }.sortedBy { it.lastModified() }.forEach { file ->
            if (total <= goal) return
            val length = file.length()
            if (file.delete()) {
                total -= length
                filesTally.add(-length)
            }
        }
    }

    fun forget(id: String) {
        File(filesDir, id).let { f -> val n = f.length(); if (f.delete()) filesTally.add(-n) }
        File(headsDir, id).let { f -> val n = f.length(); if (f.delete()) headsTally.add(-n) }
        heads.remove(id)
    }

    /** Bytes of the files in a folder: listed once, then kept up to date by each write and delete. */
    private class Tally(private val dir: File, private val counts: (File) -> Boolean) {
        private var bytes = -1L

        @Synchronized
        fun total(): Long {
            if (bytes < 0) bytes = dir.listFiles().orEmpty().filter { it.isFile && counts(it) }.sumOf { it.length() }
            return bytes
        }

        @Synchronized
        fun add(delta: Long) {
            if (bytes >= 0) bytes = (bytes + delta).coerceAtLeast(0)
        }

        @Synchronized
        fun set(value: Long) {
            bytes = value
        }
    }

    /** One [Mutex] per key while anyone uses it. */
    private class Locks {
        private val held = HashMap<String, Pair<Mutex, Int>>()

        suspend fun <T> with(key: String, block: suspend () -> T): T {
            val mutex = synchronized(held) {
                val (m, users) = held[key] ?: (Mutex() to 0)
                held[key] = m to users + 1
                m
            }
            try {
                return mutex.withLock { block() }
            } finally {
                synchronized(held) {
                    val (m, users) = held[key]!!
                    if (users <= 1) held.remove(key) else held[key] = m to users - 1
                }
            }
        }
    }

    /**
     * Memory back to Android ([android.content.ComponentCallbacks2] levels):
     * the app left the screen, a quarter of the heads stays (going back to it
     * shows the list at once); in the background list, none.
     */
    fun trimMemory(level: Int) {
        when {
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> heads.evictAll()
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> heads.trimToSize(heads.maxSize() / 4)
        }
    }

    fun clear() {
        prefetchJob?.cancel()
        filesDir.listFiles().orEmpty().forEach { it.delete() }
        headsDir.listFiles().orEmpty().forEach { it.delete() }
        filesTally.set(-1)
        headsTally.set(-1)
        heads.evictAll()
    }

    companion object {
        /** 4 GB: pictures and videos once seen open without Drive. */
        const val DEFAULT_LIMIT = 4L * 1024 * 1024 * 1024
        private const val KEY_LIMIT = "limit"
        /** Heads in memory: a sixteenth of the app's memory, at most 48 MB (some 2,000 small pictures). */
        private val HEAD_MEMORY = (Runtime.getRuntime().maxMemory() / 16).coerceIn(8L * 1024 * 1024, 48L * 1024 * 1024).toInt()
        /** A head without its picture: header, name, sizes (and the object around it). */
        private const val HEAD_OVERHEAD = 1024
        /** Heads fetched ahead at once ([prefetchHeads]); each is one small read, within Drive's limits ([su.afk.kemonos.vault.drive.DriveLimits]). */
        private const val PREFETCH_PARALLEL = 6
        /** Heads of at most this many files ahead per folder. */
        private const val PREFETCH_MAX = 600
        /** The phone keeps at least this much free whatever the cache limit. */
        private const val KEEP_FREE = 2L * 1024 * 1024 * 1024
        /** …but the cache may keep this much in any case. */
        private const val MIN_LIMIT = 256L * 1024 * 1024
        /** Heads of a pack up to this much come in one read; a larger pack is read member by member. */
        private const val HEADS_READ_MAX = 8L * 1024 * 1024
        private const val PROGRESS_MS = 100L
        /** Heads (small pictures) kept on disk at most: some 20,000 files' worth. */
        private const val HEADS_LIMIT = 768L * 1024 * 1024
    }
}
