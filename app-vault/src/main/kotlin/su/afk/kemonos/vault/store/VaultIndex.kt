package su.afk.kemonos.vault.store

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import su.afk.kemonos.vault.crypto.LocalSeal
import su.afk.kemonos.vault.drive.DriveEntry
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class StoredIndex(
    val vaultId: String,
    val rootId: String,
    val syncedAt: Long,
    val nodes: List<VNode>,
)

/** A full read of the vault from Drive, for the screen. */
data class SyncState(val running: Boolean = false, val read: Int = 0, val error: String? = null, val syncedAt: Long = 0)

/**
 * The vault's names, on the phone.
 *
 * Read from Drive in full when the vault is first opened here and when asked
 * ([refresh]); after that every upload and deletion of this app updates it as
 * it happens. Stored sealed with the vault key ([LocalSeal]), so the app's own
 * storage holds no creator, post or file name in the clear.
 */
@Singleton
class VaultIndex @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val session: VaultSession,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File(context.noBackupFilesDir, "vault-index.sealed")
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()

    private val _tree = MutableStateFlow<VaultTree?>(null)

    /** null while the vault is not open here. */
    val tree: StateFlow<VaultTree?> = _tree.asStateFlow()

    private val _sync = MutableStateFlow(SyncState())
    val sync: StateFlow<SyncState> = _sync.asStateFlow()

    private var writeJob: Job? = null
    private val addedDuringSync = ArrayList<VNode>()
    private val folderLocks = HashMap<String, Mutex>()

    init {
        session.onKeyChanged { scope.launch { loadOrSync() } }
        scope.launch { loadOrSync() }
    }

    /** Reads the stored index; reads Drive when there is none (first open on this phone). */
    private suspend fun loadOrSync() {
        val key = session.key()
        val place = session.place
        if (key == null || place == null) {
            _tree.value = null
            return
        }
        val stored = runCatching {
            if (!file.isFile) return@runCatching null
            val plain = LocalSeal.open(key, PURPOSE, file.readBytes()) ?: return@runCatching null
            json.decodeFromString(StoredIndex.serializer(), plain.decodeToString())
        }.getOrNull()?.takeIf { it.vaultId == place.vaultId && it.rootId == place.rootId }
        if (stored != null) {
            _tree.value = VaultTree.of(place.rootId, stored.nodes)
            _sync.value = _sync.value.copy(syncedAt = stored.syncedAt)
            if (System.currentTimeMillis() - stored.syncedAt > STALE_MS) refresh()
        } else {
            _tree.value = VaultTree.empty(place.rootId)
            refresh()
        }
    }

    /** Reads every item of the vault from Drive again: for changes made on another phone. */
    suspend fun refresh(): Boolean {
        val names = session.nameCipher() ?: return false
        val place = session.place ?: return false
        if (_sync.value.running) return false
        _sync.value = _sync.value.copy(running = true, read = 0, error = null)
        return try {
            val nodes = ArrayList<VNode>()
            var read = 0
            session.api.list("appProperties has { key='${VaultSession.PROP_VAULT}' and value='${place.vaultId}' } and trashed = false") { page ->
                read += page.size
                _sync.value = _sync.value.copy(read = read)
                page.forEach { entry -> if (entry.id != place.rootId && entry.id != place.keyFileId) VaultSession.nodeOf(entry, names)?.let(nodes::add) }
            }
            lock.withLock {
                /** Items this app put up while the listing ran may be missing from its pages. */
                val late = synchronized(addedDuringSync) { addedDuringSync.toList().also { addedDuringSync.clear() } }
                _tree.value = VaultTree.of(place.rootId, nodes).plusAll(late)
            }
            val now = System.currentTimeMillis()
            _sync.value = SyncState(running = false, read = read, syncedAt = now)
            persistSoon(now)
            true
        } catch (error: Exception) {
            _sync.value = _sync.value.copy(running = false, error = error.message ?: error.javaClass.simpleName)
            false
        }
    }

    /** An item this app just put on Drive. */
    suspend fun add(entry: DriveEntry) {
        val names = session.nameCipher() ?: return
        val node = VaultSession.nodeOf(entry, names) ?: return
        lock.withLock { _tree.value = _tree.value?.plus(node) }
        if (_sync.value.running) synchronized(addedDuringSync) { addedDuringSync += node }
        persistSoon()
    }

    private val later = ArrayList<VNode>()
    private var laterJob: Job? = null

    /**
     * A file this app just put on Drive, shown together with the others that
     * arrive within a moment: many uploads at once make one new tree a
     * fraction of a second, not one each (every new tree is a copy, and the
     * lists are worked out again for it). [flush] shows them at once.
     */
    fun addLater(entry: DriveEntry) {
        val names = session.nameCipher() ?: return
        val node = VaultSession.nodeOf(entry, names) ?: return
        if (_sync.value.running) synchronized(addedDuringSync) { addedDuringSync += node }
        synchronized(later) {
            later += node
            if (later.size >= LATER_MAX) {
                scope.launch { flush() }
            } else if (laterJob?.isActive != true) {
                laterJob = scope.launch {
                    delay(LATER_MS)
                    flush()
                }
            }
        }
    }

    /** Files waiting in [addLater], into the tree now. */
    suspend fun flush() {
        val nodes = synchronized(later) { later.toList().also { later.clear() } }
        if (nodes.isEmpty()) return
        lock.withLock { _tree.value = _tree.value?.plusAll(nodes) }
        persistSoon()
    }

    /** Moves an item (and what is in it) to the Drive trash; it can be put back from Drive for 30 days. */
    suspend fun trash(id: String) {
        session.api.trash(id)
        remove(id)
    }

    suspend fun remove(id: String) {
        lock.withLock { _tree.value = _tree.value?.minus(id) }
        persistSoon()
    }

    /**
     * The Drive folder for [path] below the vault folder, made where missing:
     * `[creator, post]` → the post's folder. Names are encrypted ([su.afk.kemonos.vault.crypto.NameCipher]).
     *
     * Looks on Drive before making a folder, so a folder another phone made
     * (and this index does not know yet) is used, not doubled.
     */
    suspend fun ensureFolder(path: List<String>): String {
        val names = session.nameCipher() ?: error("vault not open")
        val place = session.place ?: error("vault not open")
        var at = place.rootId
        for (name in path) {
            val parent = at
            val known = _tree.value?.childrenOf(parent)?.firstOrNull { it.folder && it.name == name }
            if (known != null) {
                at = known.id
                continue
            }
            /** One lock per folder to make: different folders are made at the same time, one folder only once. */
            val lock = synchronized(folderLocks) { folderLocks.getOrPut("$parent/$name") { Mutex() } }
            at = lock.withLock {
                _tree.value?.childrenOf(parent)?.firstOrNull { it.folder && it.name == name }?.id ?: run {
                    val encrypted = names.encrypt(name)
                    val found = session.api.children(parent, encrypted).firstOrNull { it.isFolder }
                    val entry = found ?: session.api.createFolder(encrypted, parent, session.propertiesFor(folder = true))
                    add(entry)
                    entry.id
                }
            }
        }
        return at
    }

    private fun persistSoon(syncedAt: Long? = null) {
        writeJob?.cancel()
        writeJob = scope.launch {
            delay(WRITE_DELAY_MS)
            write(syncedAt ?: _sync.value.syncedAt)
        }
    }

    private suspend fun write(syncedAt: Long) = withContext(Dispatchers.IO) {
        val key = session.key() ?: return@withContext
        val place = session.place ?: return@withContext
        val tree = _tree.value ?: return@withContext
        val stored = StoredIndex(place.vaultId, place.rootId, syncedAt, tree.nodes().toList())
        val sealed = LocalSeal.seal(key, PURPOSE, json.encodeToString(StoredIndex.serializer(), stored).toByteArray())
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(sealed)
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    private companion object {
        const val PURPOSE = "index"
        const val WRITE_DELAY_MS = 1_500L
        const val LATER_MS = 400L
        const val LATER_MAX = 64
        /** A day: changes from another phone show up by then even without a pull. */
        const val STALE_MS = 24 * 60 * 60_000L
    }
}
