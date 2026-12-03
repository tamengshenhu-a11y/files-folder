package su.afk.kemonos.vault.store

import android.content.Context
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.crypto.FileByteSource
import su.afk.kemonos.vault.crypto.VaultFormat
import su.afk.kemonos.vault.crypto.VaultHead
import su.afk.kemonos.vault.crypto.VaultReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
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
 */
@Singleton
class VaultCache @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val session: VaultSession,
) {
    private val filesDir = File(context.cacheDir, "vault-files").apply { mkdirs() }
    private val headsDir = File(context.cacheDir, "vault-heads").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("vault_cache", Context.MODE_PRIVATE)

    private val heads = object : LruCache<String, VaultHead>(HEAD_MEMORY) {}
    private val headLocks = ConcurrentHashMap<String, Mutex>()
    private val fileLocks = ConcurrentHashMap<String, Mutex>()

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
        session.onKeyChanged { if (session.key() == null) clear() }
    }

    /** Meta and small picture of a file: from memory, from disk, or the first bytes from Drive. */
    suspend fun head(id: String): VaultHead? {
        heads.get(id)?.let { return it }
        val key = session.key() ?: return null
        return headLocks.getOrPut(id) { Mutex() }.withLock {
            heads.get(id)?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                val bytes = headBytes(id) ?: return@withContext null
                runCatching { VaultHead.parse(bytes, key) }.getOrNull()?.also { heads.put(id, it) }
            }
        }
    }

    private suspend fun headBytes(id: String): ByteArray? {
        val onDisk = File(headsDir, id)
        if (onDisk.isFile) return onDisk.readBytes()
        val local = File(filesDir, id)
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
        runCatching { onDisk.writeBytes(bytes) }
        return bytes
    }

    fun thumbnailCached(id: String): ByteArray? = heads.get(id)?.thumbnail

    suspend fun thumbnail(id: String): ByteArray? = head(id)?.thumbnail

    fun isLocal(id: String): Boolean = File(filesDir, id).isFile

    /**
     * The whole encrypted file on the phone, fetched from Drive if needed.
     * A cut-off fetch continues where it stopped.
     */
    suspend fun local(id: String, progress: (done: Long, total: Long) -> Unit = { _, _ -> }): File =
        fileLocks.getOrPut(id) { Mutex() }.withLock {
            val target = File(filesDir, id)
            if (target.isFile) {
                target.setLastModified(System.currentTimeMillis())
                return@withLock target
            }
            withContext(Dispatchers.IO) {
                val entry = session.api.get(id)
                val total = entry.bytes
                val part = File(filesDir, "$id.part")
                val from = if (part.isFile && part.length() < total) part.length() else 0L
                if (from == 0L) part.delete()
                try {
                    FileOutputStream(part, from > 0).use { out ->
                        session.api.download(id, out, from) { done ->
                            _fetching.value = _fetching.value + (id to (done to total))
                            progress(done, total)
                        }
                    }
                } finally {
                    _fetching.value = _fetching.value - id
                }
                if (total >= 0 && part.length() != total) throw IOException("download incomplete")
                if (!part.renameTo(target)) throw IOException("cannot keep the download")
                trim(keep = id)
                target
            }
        }

    /** Reads a file of the vault (fetching it first). Close it after use. */
    suspend fun reader(id: String, progress: (Long, Long) -> Unit = { _, _ -> }): VaultReader {
        val key = session.key() ?: throw IOException("vault locked")
        val file = local(id, progress)
        return withContext(Dispatchers.IO) { VaultReader(FileByteSource(file), key) }
    }

    /** A reader only if the encrypted copy is here already (no network). */
    fun readerIfLocal(id: String): VaultReader? {
        val key = session.key() ?: return null
        val file = File(filesDir, id).takeIf { it.isFile } ?: return null
        return runCatching { VaultReader(FileByteSource(file), key) }.getOrNull()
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

    fun usedBytes(): Long = filesDir.listFiles().orEmpty().sumOf { it.length() } + headsDir.listFiles().orEmpty().sumOf { it.length() }

    /** Oldest used copies go until the rest fit under the limit. */
    fun trim(keep: String? = null) {
        val files = filesDir.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") }
        var total = files.sumOf { it.length() }
        val limit = limitBytes
        if (total <= limit) return
        files.filter { it.name != keep }.sortedBy { it.lastModified() }.forEach { file ->
            if (total <= limit) return
            total -= file.length()
            file.delete()
        }
    }

    fun forget(id: String) {
        File(filesDir, id).delete()
        File(headsDir, id).delete()
        heads.remove(id)
    }

    fun clear() {
        filesDir.listFiles().orEmpty().forEach { it.delete() }
        headsDir.listFiles().orEmpty().forEach { it.delete() }
        heads.evictAll()
    }

    companion object {
        const val DEFAULT_LIMIT = 1024L * 1024 * 1024
        private const val KEY_LIMIT = "limit"
        private const val HEAD_MEMORY = 600
    }
}
