package su.afk.kemonos.vault.store

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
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
import java.io.FileOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import su.afk.kemonos.vault.crypto.LocalSeal
import su.afk.kemonos.vault.crypto.MasterKey
import su.afk.kemonos.vault.crypto.PackDirectory
import su.afk.kemonos.vault.crypto.VaultPack
import su.afk.kemonos.vault.drive.DriveEntry
import su.afk.kemonos.vault.drive.DriveHttpException
import java.util.concurrent.ConcurrentHashMap
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class StoredIndex(
    val vaultId: String,
    val rootId: String,
    val syncedAt: Long,
    val nodes: List<VNode>,
    /** Packs of small files: their sealed directory and which members were deleted. */
    val packs: List<StoredPack> = emptyList(),
)

@Serializable
private data class StoredPack(val id: String, val sealed: String, val deleted: List<Int> = emptyList())

/** A pack of small files ([VaultPack]) as this phone knows it. */
class PackInfo(val id: String, val sealed: ByteArray, val directory: PackDirectory, val deleted: Set<Int>)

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
    /** One write at a time: a slow write of a big index must not share its temp file with the next. */
    private val writeLock = Mutex()

    private val _tree = MutableStateFlow<VaultTree?>(null)

    /** null while the vault is not open here. */
    val tree: StateFlow<VaultTree?> = _tree.asStateFlow()

    private val _sync = MutableStateFlow(SyncState())
    val sync: StateFlow<SyncState> = _sync.asStateFlow()

    private var writeJob: Job? = null
    /** When the oldest change not yet written was made (0: none waiting). */
    private var firstUnwritten = 0L
    private val addedDuringSync = ArrayList<VNode>()
    private val folderLocks = HashMap<String, Mutex>()

    /** Packs of small files, by Drive id: where each member's bytes are. */
    private val packs = ConcurrentHashMap<String, PackInfo>()
    private val packLocks = ConcurrentHashMap<String, Mutex>()

    /** The pack [packId] (for the bytes of its members); null when not known here. */
    fun pack(packId: String): PackInfo? = packs[packId]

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
            val opened = HashMap<String, PackInfo>()
            stored.packs.forEach { kept ->
                val sealed = su.afk.kemonos.vault.crypto.Primitives.fromB64Url(kept.sealed) ?: return@forEach
                openPack(key, kept.id, sealed, kept.deleted.toSet())?.let { opened[kept.id] = it }
            }
            /** Locked or switched while the file was read: the old vault's tree must not come back. */
            val current = lock.withLock {
                if (session.key() !== key || session.place != place) return@withLock false
                packs.clear()
                packs.putAll(opened)
                _tree.value = VaultTree.of(place.rootId, stored.nodes)
                true
            }
            if (!current) return
            _sync.value = _sync.value.copy(syncedAt = stored.syncedAt)
            if (System.currentTimeMillis() - stored.syncedAt > STALE_MS) refresh()
        } else {
            val current = lock.withLock {
                if (session.key() !== key || session.place != place) return@withLock false
                _tree.value = VaultTree.empty(place.rootId)
                true
            }
            if (current) refresh()
        }
    }

    /** Reads every item of the vault from Drive again: for changes made on another phone. */
    suspend fun refresh(): Boolean {
        val names = session.nameCipher() ?: return false
        val place = session.place ?: return false
        val key = session.key() ?: return false
        /** One listing at a time: checked and marked in one step, so two can never start together. */
        val before = _sync.value
        if (before.running || !_sync.compareAndSet(before, before.copy(running = true, read = 0, error = null))) return false
        return try {
            val nodes = ArrayList<VNode>()
            val found = HashMap<String, PackInfo>()
            var read = 0
            session.api.list("appProperties has { key='${VaultSession.PROP_VAULT}' and value='${place.vaultId}' } and trashed = false") { page ->
                page.forEach { entry ->
                    if (entry.id == place.rootId || entry.id == place.keyFileId) return@forEach
                    val pack = packOf(key, entry)
                    if (pack != null) {
                        found[entry.id] = pack
                        nodes += membersOf(pack, entry)
                    } else {
                        VaultSession.nodeOf(entry, names)?.let(nodes::add)
                    }
                }
                read = nodes.size
                _sync.value = _sync.value.copy(read = read)
            }
            val current = lock.withLock {
                /**
                 * The vault was locked or another account opened while the
                 * listing ran: what it read belongs to the old vault and must
                 * not come back into memory or be sealed under the new one.
                 */
                if (session.key() !== key || session.place != place) {
                    synchronized(addedDuringSync) { addedDuringSync.clear() }
                    return@withLock false
                }
                packs.keys.retainAll(found.keys + recentPacks())
                packs.putAll(found)
                /** Items this app put up while the listing ran may be missing from its pages. */
                val late = synchronized(addedDuringSync) { addedDuringSync.toList().also { addedDuringSync.clear() } }
                _tree.value = VaultTree.of(place.rootId, nodes).plusAll(late)
                true
            }
            if (!current) {
                _sync.value = _sync.value.copy(running = false)
                /** The vault open now (if any) gets its own listing. */
                if (session.place != null) scope.launch { refresh() }
                return false
            }
            val now = System.currentTimeMillis()
            _sync.value = SyncState(running = false, read = read, syncedAt = now)
            persistSoon(now)
            true
        } catch (cancelled: CancellationException) {
            _sync.value = _sync.value.copy(running = false)
            throw cancelled
        } catch (error: Exception) {
            _sync.value = _sync.value.copy(running = false, error = error.message ?: error.javaClass.simpleName)
            false
        }
    }

    /** An item this app just put on Drive (a pack: every member). */
    suspend fun add(entry: DriveEntry) {
        val nodes = nodesOf(entry)
        if (nodes.isEmpty()) return
        lock.withLock {
            _tree.value = _tree.value?.plusAll(nodes)
            /** Under the same lock as the tree: a listing that ends now still keeps these. */
            if (_sync.value.running) synchronized(addedDuringSync) { addedDuringSync += nodes }
        }
        persistSoon()
    }

    /** The items [entry] shows in the vault: itself, or a pack's members; also learns the pack. */
    private fun nodesOf(entry: DriveEntry): List<VNode> {
        val key = session.key() ?: return emptyList()
        val pack = packOf(key, entry)
        if (pack != null) {
            packs[entry.id] = pack
            synchronized(recent) { recent[entry.id] = System.currentTimeMillis() }
            return membersOf(pack, entry)
        }
        val names = session.nameCipher() ?: return emptyList()
        return listOfNotNull(VaultSession.nodeOf(entry, names))
    }

    /** Packs this app put up lately: a listing that started before may not have them. */
    private val recent = HashMap<String, Long>()

    private fun recentPacks(): Set<String> = synchronized(recent) {
        val now = System.currentTimeMillis()
        recent.values.removeAll { now - it > RECENT_MS }
        recent.keys.toSet()
    }

    private fun packOf(key: MasterKey, entry: DriveEntry): PackInfo? {
        if (entry.appProperties[VaultSession.PROP_KIND] != VaultSession.KIND_PACK) return null
        val sealed = VaultPack.fromProperties(entry.appProperties) ?: return null
        return openPack(key, entry.id, sealed, VaultPack.deletedOf(entry.appProperties))
    }

    private fun openPack(key: MasterKey, id: String, sealed: ByteArray, deleted: Set<Int>): PackInfo? =
        runCatching { PackInfo(id, sealed, VaultPack.open(key, sealed), deleted) }.getOrNull()

    private fun membersOf(pack: PackInfo, entry: DriveEntry): List<VNode> {
        val parent = entry.parents.firstOrNull() ?: return emptyList()
        return pack.directory.members.mapIndexedNotNull { i, m ->
            if (i in pack.deleted) null
            else VNode(id = VaultPack.memberId(pack.id, i), parent = parent, name = m.name, folder = false, size = m.size, modified = m.modified)
        }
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
        val nodes = nodesOf(entry)
        if (nodes.isEmpty()) return
        synchronized(later) {
            later += nodes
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
        lock.withLock {
            _tree.value = _tree.value?.plusAll(nodes)
            if (_sync.value.running) synchronized(addedDuringSync) { addedDuringSync += nodes }
        }
        persistSoon()
    }

    /**
     * Moves an item (and what is in it) to the Drive trash; it can be put back
     * from Drive for 30 days. A member of a pack is marked deleted in the
     * pack ([VaultPack.DELETED_PROPERTY]); the pack itself goes to the trash
     * with its last member. An item Drive no longer has counts as gone.
     *
     * A folder Drive refuses whole goes in pieces ([TreeTrash]); what Drive
     * still refuses stays, and the result says so. Failures that are not about
     * the item (network, sign-in, limits) are thrown.
     */
    suspend fun trash(id: String): TrashResult {
        VaultPack.splitId(id)?.let { (packId, index) ->
            trashMembers(packId, setOf(index))
            return TrashResult()
        }
        val tree = _tree.value
        val node = tree?.node(id)
        if (tree == null || node == null || !node.folder) {
            try {
                session.api.trash(id)
            } catch (missing: DriveHttpException) {
                if (missing.code != 404) throw missing
            }
            remove(id)
            return TrashResult()
        }
        val packsInside = tree.filesUnder(id).mapNotNullTo(HashSet()) { VaultPack.splitId(it.id)?.first }
        val result = TreeTrash(
            tree = tree,
            trashItem = { session.api.trash(it) },
            trashMembers = ::trashMembers,
            forget = ::remove,
        ).run(node)
        /** Packs whose folder went with them: nothing of them is left here. */
        if (packsInside.isNotEmpty()) {
            val still = _tree.value?.allFiles()?.mapNotNullTo(HashSet()) { VaultPack.splitId(it.id)?.first }.orEmpty()
            (packsInside - still).forEach { packs.remove(it) }
        }
        return result
    }

    /**
     * Deletes members [indices] of the pack [packId]: they are marked deleted
     * on Drive, and the pack goes to the trash when none is left.
     */
    private suspend fun trashMembers(packId: String, indices: Set<Int>) {
        packLocks.getOrPut(packId) { Mutex() }.withLock {
            val pack = packs[packId]
            if (pack == null) {
                lock.withLock {
                    var tree = _tree.value
                    indices.forEach { tree = tree?.minus(VaultPack.memberId(packId, it)) }
                    _tree.value = tree
                }
                persistSoon()
                return
            }
            /** What Drive has now: another phone may have deleted other members meanwhile. */
            val now = session.api.existing(packId)
            val there = now?.appProperties?.let(VaultPack::deletedOf).orEmpty()
            val deleted = pack.deleted + there + indices
            val gone = if (now == null || deleted.size >= pack.directory.size) {
                if (now != null) {
                    try {
                        session.api.trash(packId)
                    } catch (missing: DriveHttpException) {
                        if (missing.code != 404) throw missing
                    }
                }
                packs.remove(packId)
                (0 until pack.directory.size).toSet()
            } else {
                session.api.setProperties(packId, mapOf(VaultPack.DELETED_PROPERTY to VaultPack.deletedProperty(deleted)))
                packs[packId] = PackInfo(packId, pack.sealed, pack.directory, deleted)
                deleted
            }
            lock.withLock {
                var tree = _tree.value
                gone.forEach { tree = tree?.minus(VaultPack.memberId(packId, it)) }
                _tree.value = tree
            }
            persistSoon()
        }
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
            val known = _tree.value?.folderNamed(parent, name)
            if (known != null) {
                at = known.id
                continue
            }
            /** One lock per folder to make: different folders are made at the same time, one folder only once. */
            val lock = synchronized(folderLocks) { folderLocks.getOrPut("$parent/$name") { Mutex() } }
            at = lock.withLock {
                _tree.value?.folderNamed(parent, name)?.id ?: run {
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

    /**
     * Writes the index a moment after the last change; during a long run of
     * changes (an upload) at least every [WRITE_MAX_DELAY_MS], so a closed app
     * loses little.
     */
    @Synchronized
    private fun persistSoon(syncedAt: Long? = null) {
        val now = System.currentTimeMillis()
        if (firstUnwritten == 0L) firstUnwritten = now
        val wait = (WRITE_DELAY_MS).coerceAtMost((firstUnwritten + WRITE_MAX_DELAY_MS - now).coerceAtLeast(0))
        writeJob?.cancel()
        writeJob = scope.launch {
            delay(wait)
            synchronized(this@VaultIndex) { firstUnwritten = 0L }
            write(syncedAt ?: _sync.value.syncedAt)
        }
    }

    private suspend fun write(syncedAt: Long) = writeLock.withLock { writeNow(syncedAt) }

    private suspend fun writeNow(syncedAt: Long) = withContext(Dispatchers.IO) {
        val key = session.key() ?: return@withContext
        val place = session.place ?: return@withContext
        val tree = _tree.value ?: return@withContext
        val nodes = tree.nodes().toList()
        val live = nodes.mapNotNullTo(HashSet()) { node -> VaultPack.splitId(node.id)?.first }
        val kept = packs.values.filter { it.id in live }.map { StoredPack(it.id, su.afk.kemonos.vault.crypto.Primitives.toB64Url(it.sealed), it.deleted.sorted()) }
        val stored = StoredIndex(place.vaultId, place.rootId, syncedAt, nodes, kept)
        val sealed = LocalSeal.seal(key, PURPOSE, json.encodeToString(StoredIndex.serializer(), stored).toByteArray())
        val temp = File(file.parentFile, file.name + ".tmp")
        /** On disk before the rename: a power cut leaves the old index or the new one, never half of one. */
        FileOutputStream(temp).use { out ->
            out.write(sealed)
            out.fd.sync()
        }
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    private companion object {
        const val PURPOSE = "index"
        const val WRITE_DELAY_MS = 1_500L
        const val WRITE_MAX_DELAY_MS = 10_000L
        const val RECENT_MS = 10 * 60_000L
        const val LATER_MS = 400L
        const val LATER_MAX = 64
        /** A day: changes from another phone show up by then even without a pull. */
        const val STALE_MS = 24 * 60 * 60_000L
    }
}
