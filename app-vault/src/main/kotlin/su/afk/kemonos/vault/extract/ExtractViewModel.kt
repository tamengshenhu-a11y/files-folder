package su.afk.kemonos.vault.extract

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.LevelSetting
import su.afk.kemonos.vault.files.LevelSettings
import su.afk.kemonos.vault.files.LevelStore
import su.afk.kemonos.vault.files.NaturalOrder
import su.afk.kemonos.vault.files.RootLayout
import su.afk.kemonos.vault.files.SortKey
import su.afk.kemonos.vault.files.VaultPaths
import su.afk.kemonos.vault.files.VaultRoot
import su.afk.kemonos.vault.files.extensionOf
import su.afk.kemonos.vault.store.VaultTree
import java.io.File
import javax.inject.Inject

enum class ArchiveStatus { CHECKING, OPEN, LOCKED, DONE, UNSUPPORTED, UNREADABLE }

data class ArchiveItem(
    /** Vault path ([VaultPaths]). */
    val path: String,
    val name: String,
    val creator: String?,
    /** Folder of the archive from the root down, for telling posts apart. */
    val folder: String,
    val size: Long,
    val modified: Long,
    val status: ArchiveStatus = ArchiveStatus.CHECKING,
    /** The post folder's name (the folder right under the creator), for the 投稿 level. */
    val post: String = "",
) {
    val extension: String get() = extensionOf(name)
}

enum class ArchiveFilter { WAITING, LOCKED, DONE, ALL }

data class BulkProgress(val done: Int, val total: Int, val current: String)

data class BulkSummary(val unpacked: Int, val locked: Int, val failed: Int)

data class ExtractState(
    val open: Boolean = false,
    val rootPath: String = VaultPaths.ROOT.path,
    val scanning: Boolean = true,
    val items: List<ArchiveItem> = emptyList(),
    val filter: ArchiveFilter = ArchiveFilter.WAITING,
    val bulk: BulkProgress? = null,
    val summary: BulkSummary? = null,
    val showBook: Boolean = false,
    /** Sort and filter per level; [editLevel] is the one the bar changes. */
    val levels: LevelSettings = LevelSettings(),
    val editLevel: Level = Level.FILES,
    val presentLevels: List<Level> = listOf(Level.CREATOR, Level.POST, Level.FILES),
    /** What the list shows, worked out in the ViewModel so composition only reads it. */
    val shown: List<ArchiveItem> = emptyList(),
    /** [shown] by creator folder, in list order. null = outside any creator folder. */
    val groups: List<Pair<String?, List<ArchiveItem>>> = emptyList(),
    val counts: Map<ArchiveFilter, Int> = emptyMap(),
    /** Archives in [shown] that bulk unpacking would try. */
    val eligible: Int = 0,
    /** Formats among the archives, for the 「ファイル」 level's chips. */
    val extensions: List<Pair<String, Int>> = emptyList(),
) {
    val query: String get() = levels[editLevel].query
}

private fun ArchiveItem.matches(filter: ArchiveFilter): Boolean = when (filter) {
    ArchiveFilter.ALL -> true
    ArchiveFilter.WAITING -> status != ArchiveStatus.DONE
    ArchiveFilter.LOCKED -> status == ArchiveStatus.LOCKED
    ArchiveFilter.DONE -> status == ArchiveStatus.DONE
}

private fun ArchiveItem.canBulk(): Boolean =
    status == ArchiveStatus.OPEN || status == ArchiveStatus.LOCKED || status == ArchiveStatus.CHECKING

private fun String.has(query: String) = query.isBlank() || contains(query.trim(), ignoreCase = true)

/** Order of a group of things that have a name, a newest time and a size, by one level's setting. */
private fun <T> LevelSetting.comparator(name: (T) -> String, time: (T) -> Long, size: (T) -> Long): Comparator<T> {
    val byName = Comparator<T> { a, b -> NaturalOrder.compare(name(a), name(b)) }
    val primary = when (key) {
        SortKey.NAME -> byName
        SortKey.ADDED -> compareBy<T> { time(it) }.then(byName)
        SortKey.SIZE -> compareBy<T> { size(it) }.then(byName)
        SortKey.FORMAT -> compareBy<T> { extensionOf(name(it)) }.then(byName)
    }
    return if (ascending) primary else primary.reversed()
}

/**
 * Recomputes the derived fields; called on every change to items, filter or levels.
 *
 * Each level sorts and filters its own part: 作者 the creator groups, 投稿 the
 * post folders inside a group, ファイル the archives inside a post.
 */
internal fun ExtractState.derive(): ExtractState {
    val creatorSetting = levels[Level.CREATOR]
    val postSetting = levels[Level.POST]
    val fileSetting = levels[Level.FILES]
    val shown = items.filter { item ->
        item.matches(filter) &&
            (item.creator ?: "").has(creatorSetting.query) &&
            item.post.has(postSetting.query) &&
            item.name.has(fileSetting.query) &&
            (fileSetting.extensions.isEmpty() || item.extension in fileSetting.extensions)
    }
    val byCreator = shown.groupBy { it.creator }
    val creatorOrder = creatorSetting.comparator<Pair<String?, List<ArchiveItem>>>(
        name = { it.first ?: "" },
        time = { group -> group.second.maxOf { it.modified } },
        size = { group -> group.second.sumOf { it.size } },
    )
    val fileOrder = fileSetting.comparator<ArchiveItem>({ it.name }, { it.modified }, { it.size })
    /** Archives outside any creator folder come last, whatever the order. */
    val (named, loose) = byCreator.toList().partition { it.first != null }
    val groups = (named.sortedWith(creatorOrder) + loose).map { (creator, list) ->
        val posts = list.groupBy { it.folder }.toList().sortedWith(
            postSetting.comparator(
                name = { it.second.first().post.ifEmpty { it.first } },
                time = { group -> group.second.maxOf { it.modified } },
                size = { group -> group.second.sumOf { it.size } },
            )
        )
        creator to posts.flatMap { (_, inPost) -> inPost.sortedWith(fileOrder) }
    }
    return copy(
        shown = groups.flatMap { it.second },
        groups = groups,
        counts = ArchiveFilter.entries.associateWith { f -> items.count { it.matches(f) } },
        eligible = shown.count { it.canBulk() },
        extensions = items.groupingBy { it.extension }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key to it.value },
    )
}

/**
 * The Unpack menu: every archive in the vault, by creator.
 *
 * Archives still in the vault are the ones that need something: a password
 * that was not in the post, or a format the downloader could not open. With
 * "delete after unpacking" off, finished ones stay and are marked done.
 */
@HiltViewModel
class ExtractViewModel @Inject constructor(
    @param:ApplicationContext context: Context,
    private val root: VaultRoot,
    private val service: ExtractService,
) : ViewModel() {

    private val levelStore = LevelStore(context, LevelStore.EXTRACT)

    private val _state = MutableStateFlow(ExtractState(levels = levelStore.value).derive())
    val state: StateFlow<ExtractState> = _state.asStateFlow()

    val passwords = service.passwords.book

    private var layout: RootLayout? = null
    private var tree: VaultTree? = null

    private fun update(transform: (ExtractState) -> ExtractState) = _state.update { transform(it).derive() }
    private var scanJob: Job? = null
    private var bulkJob: Job? = null
    @Volatile private var bulkCancelled = false

    init {
        viewModelScope.launch {
            combine(root.layout, root.index.tree) { l, t -> l to t }.collect { (l, t) ->
                layout = l
                tree = t
                val present = Level.present(l.creatorDepth).filter { it == Level.CREATOR || it == Level.POST || it == Level.FILES }
                update { it.copy(open = t != null, presentLevels = present) }
                rescan()
            }
        }
        viewModelScope.launch { service.changes.drop(1).collect { rescan() } }
        viewModelScope.launch { levelStore.settings.collect { levels -> update { it.copy(levels = levels) } } }
    }

    fun onResume() = rescan()

    fun rescan() {
        val current = layout ?: return
        val t = tree
        scanJob?.cancel()
        if (t == null) {
            update { it.copy(items = emptyList(), scanning = false) }
            return
        }
        scanJob = viewModelScope.launch {
            update { it.copy(scanning = true) }
            val found = withContext(Dispatchers.Default) { scan(current, t) }
            /** Keep known states while re-checking, so the list does not flash. */
            val known = _state.value.items.associateBy { it.path }
            update { s ->
                s.copy(items = found.map { item ->
                    known[item.path]?.takeIf { it.size == item.size && it.modified == item.modified }
                        ?.let { item.copy(status = it.status) } ?: item
                })
            }
            withContext(Dispatchers.IO) {
                val checked = HashMap<String, ArchiveStatus>()
                var last = System.currentTimeMillis()
                fun publish() {
                    val snapshot = HashMap(checked)
                    update { s -> s.copy(items = s.items.map { item -> snapshot[item.path]?.let { item.copy(status = it) } ?: item }) }
                }
                found.forEach { item ->
                    if (!isActive) return@withContext
                    checked[item.path] = statusOf(item)
                    if (System.currentTimeMillis() - last > 300) {
                        last = System.currentTimeMillis()
                        publish()
                    }
                }
                publish()
            }
            update { it.copy(scanning = false) }
        }
    }

    fun setFilter(filter: ArchiveFilter) = update { it.copy(filter = filter) }

    /** The search box writes the name filter of the level being edited. */
    fun setQuery(query: String) = levelStore.update(_state.value.editLevel) { it.copy(query = query) }

    fun showBook(show: Boolean) = update { it.copy(showBook = show) }
    fun dismissSummary() = update { it.copy(summary = null) }

    // ---- per-level sort and filter ---------------------------------------------------------

    fun selectLevel(level: Level) = update { it.copy(editLevel = level) }
    fun setSort(key: SortKey) = levelStore.update(_state.value.editLevel) { it.pick(key) }
    fun toggleExtension(ext: String) = levelStore.update(Level.FILES) { s ->
        s.copy(extensions = if (ext in s.extensions) s.extensions - ext else s.extensions + ext)
    }
    fun clearFilter() = levelStore.update(_state.value.editLevel) { it.copy(extensions = emptySet(), query = "") }
    fun applyBelow() = levelStore.applyBelow(_state.value.editLevel)
    fun resetLevel() = levelStore.reset(_state.value.editLevel)

    /** The book is a file: written on IO, the screen follows through its StateFlow. */
    fun addPassword(creator: String, password: String) {
        viewModelScope.launch(Dispatchers.IO) { service.passwords.add(creator, password) }
    }

    fun forgetPassword(creator: String, password: String) {
        viewModelScope.launch(Dispatchers.IO) { service.passwords.forget(creator, password) }
    }

    /** Creators that have archives here, for adding a password to one by hand. */
    fun creators(): List<String> =
        (_state.value.items.mapNotNull { it.creator } + passwords.value.keys).distinct().sortedWith(NaturalOrder)

    /**
     * Unpacks every archive in the current list that is not done, one after
     * another, with the default settings and the saved passwords.
     */
    fun unpackShown() {
        if (bulkJob?.isActive == true) return
        val targets = _state.value.shown.filter { it.canBulk() }
        if (targets.isEmpty()) return
        bulkCancelled = false
        bulkJob = viewModelScope.launch {
            var unpacked = 0
            var locked = 0
            var failed = 0
            targets.forEachIndexed { index, item ->
                if (bulkCancelled) return@forEachIndexed
                update { it.copy(bulk = BulkProgress(index, targets.size, item.name)) }
                when (service.unpackWithDefaults(File(item.path))) {
                    is UnpackResult.Done -> unpacked++
                    is UnpackResult.NeedsPassword -> locked++
                    else -> failed++
                }
            }
            update { it.copy(bulk = null, summary = BulkSummary(unpacked, locked, failed)) }
            rescan()
        }
    }

    fun cancelBulk() {
        bulkCancelled = true
    }

    private fun scan(layout: RootLayout, t: VaultTree): List<ArchiveItem> =
        t.allFiles()
            .filter { Unpacker.typeOf(File(it.name)) != null && !Unpacker.isLaterRarVolume(it.name) }
            .mapNotNull { node ->
                val segments = t.pathOf(node.id) ?: return@mapNotNull null
                val file = VaultPaths.fileOf(segments)
                val creatorDepth = layout.creatorDepth
                ArchiveItem(
                    path = file.path,
                    name = node.name,
                    creator = layout.creatorOf(file),
                    folder = segments.dropLast(1).joinToString("/"),
                    size = node.size,
                    modified = node.modified,
                    post = segments.getOrNull(if (creatorDepth == null) 0 else creatorDepth + 1)
                        ?.takeIf { segments.size > (if (creatorDepth == null) 1 else creatorDepth + 2) }.orEmpty(),
                )
            }
            .toList()

    /** The unpack record first, then what the archive said when it was uploaded. */
    private suspend fun statusOf(item: ArchiveItem): ArchiveStatus {
        val node = root.nodeOf(item.path) ?: return ArchiveStatus.UNREADABLE
        if (service.ledger.isDone(node.id, node.size)) return ArchiveStatus.DONE
        return when (service.lockedInVault(File(item.path))) {
            true -> ArchiveStatus.LOCKED
            false -> ArchiveStatus.OPEN
            null -> if (Unpacker.typeOf(File(item.name)) == ArchiveType.RAR) ArchiveStatus.OPEN else ArchiveStatus.UNREADABLE
        }
    }
}
