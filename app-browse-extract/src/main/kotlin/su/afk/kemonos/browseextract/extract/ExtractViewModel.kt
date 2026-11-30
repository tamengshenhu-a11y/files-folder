package su.afk.kemonos.browseextract.extract

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import su.afk.kemonos.browseextract.files.ARRIVALS_EVERY_MS
import su.afk.kemonos.pawchive.archive.PawDownloadFinisher
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import su.afk.kemonos.browseextract.files.DownloadRoot
import su.afk.kemonos.browseextract.files.NaturalOrder
import su.afk.kemonos.browseextract.files.RootLayout
import java.io.File
import javax.inject.Inject

enum class ArchiveStatus { CHECKING, OPEN, LOCKED, DONE, UNSUPPORTED, UNREADABLE }

data class ArchiveItem(
    val path: String,
    val name: String,
    val creator: String?,
    /** Folder of the archive from the root down, for telling posts apart. */
    val folder: String,
    val size: Long,
    val modified: Long,
    val status: ArchiveStatus = ArchiveStatus.CHECKING,
)

enum class ArchiveFilter { WAITING, LOCKED, DONE, ALL }

data class BulkProgress(val done: Int, val total: Int, val current: String)

data class BulkSummary(val unpacked: Int, val locked: Int, val failed: Int)

data class ExtractState(
    val hasAccess: Boolean = true,
    val rootPath: String = "",
    val scanning: Boolean = true,
    val items: List<ArchiveItem> = emptyList(),
    val filter: ArchiveFilter = ArchiveFilter.WAITING,
    val query: String = "",
    val bulk: BulkProgress? = null,
    val summary: BulkSummary? = null,
    val showBook: Boolean = false,
    /** What the list shows, worked out in the ViewModel so composition only reads it. */
    val shown: List<ArchiveItem> = emptyList(),
    /** [shown] by creator folder, in list order. null = outside any creator folder. */
    val groups: List<Pair<String?, List<ArchiveItem>>> = emptyList(),
    val counts: Map<ArchiveFilter, Int> = emptyMap(),
    /** Archives in [shown] that bulk unpacking would try. */
    val eligible: Int = 0,
)

private fun ArchiveItem.matches(filter: ArchiveFilter): Boolean = when (filter) {
    ArchiveFilter.ALL -> true
    ArchiveFilter.WAITING -> status != ArchiveStatus.DONE
    ArchiveFilter.LOCKED -> status == ArchiveStatus.LOCKED
    ArchiveFilter.DONE -> status == ArchiveStatus.DONE
}

private fun ArchiveItem.canBulk(): Boolean =
    status == ArchiveStatus.OPEN || status == ArchiveStatus.LOCKED || status == ArchiveStatus.CHECKING

/** Recomputes the derived fields; called on every change to items, filter or query. */
internal fun ExtractState.derive(): ExtractState {
    val q = query.trim()
    val shown = items.filter { item ->
        item.matches(filter) && (q.isEmpty() || item.name.contains(q, ignoreCase = true) ||
            item.creator?.contains(q, ignoreCase = true) == true)
    }
    return copy(
        shown = shown,
        groups = shown.groupBy { it.creator }.toList(),
        counts = ArchiveFilter.entries.associateWith { f -> items.count { it.matches(f) } },
        eligible = shown.count { it.canBulk() },
    )
}

/**
 * The Unpack menu: every archive under the download root, by creator.
 *
 * Archives that are still there are the ones that need something: a password
 * that was not in the post, or a format the downloader could not open. With
 * "delete after unpacking" off, finished ones stay and are marked done.
 */
@HiltViewModel
class ExtractViewModel @Inject constructor(
    private val root: DownloadRoot,
    private val service: ExtractService,
    private val finisher: PawDownloadFinisher,
) : ViewModel() {

    private val _state = MutableStateFlow(ExtractState())
    val state: StateFlow<ExtractState> = _state.asStateFlow()

    val passwords = service.passwords.book

    private var layout: RootLayout? = null

    private fun update(transform: (ExtractState) -> ExtractState) = _state.update { transform(it).derive() }
    private var scanJob: Job? = null
    private var bulkJob: Job? = null
    @Volatile private var bulkCancelled = false

    init {
        viewModelScope.launch {
            root.layout.collect {
                layout = it
                rescan()
            }
        }
        viewModelScope.launch { service.changes.drop(1).collect { rescan() } }
        /**
         * Archives arriving while the list is open show up without leaving it.
         * Pictures and videos do not change this list, so they leave it alone.
         */
        viewModelScope.launch {
            finisher.arrivals
                .filter { Unpacker.typeOf(it) != null }
                .conflate()
                .collect {
                    rescan()
                    delay(ARRIVALS_EVERY_MS)
                }
        }
    }

    fun onResume() {
        root.topFolders.forgetDetection()
        rescan()
    }

    fun rescan() {
        val current = layout ?: return
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val access = root.hasAccess()
            update { it.copy(hasAccess = access, rootPath = current.root.absolutePath, scanning = access) }
            if (!access) return@launch
            val found = withContext(Dispatchers.IO) { scan(current) }
            /** Keep known states while re-checking, so the list does not flash. */
            val known = _state.value.items.associateBy { it.path }
            update { s ->
                s.copy(items = found.map { item ->
                    known[item.path]?.takeIf { it.size == item.size && it.modified == item.modified }
                        ?.let { item.copy(status = it.status) } ?: item
                })
            }
            withContext(Dispatchers.IO) {
                service.ledger.prune { File(it).isFile }
                /** Published in batches: one state update per archive is slow with hundreds of them. */
                val checked = HashMap<String, ArchiveStatus>()
                var last = System.currentTimeMillis()
                fun publish() {
                    val snapshot = HashMap(checked)
                    update { s -> s.copy(items = s.items.map { item -> snapshot[item.path]?.let { item.copy(status = it) } ?: item }) }
                }
                found.forEach { item ->
                    if (!isActive) return@withContext
                    checked[item.path] = statusOf(item)
                    if (System.currentTimeMillis() - last > 200) {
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
    fun setQuery(query: String) = update { it.copy(query = query) }
    fun showBook(show: Boolean) = update { it.copy(showBook = show) }
    fun dismissSummary() = update { it.copy(summary = null) }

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

    private fun scan(layout: RootLayout): List<ArchiveItem> {
        val rootDir = layout.root
        if (!rootDir.isDirectory) return emptyList()
        /** At the top of storage only the download folders are searched, never the whole phone. */
        val starts = if (layout.atStorageRoot) {
            rootDir.listFiles().orEmpty().filter { root.isShownAtTop(layout, it) }
        } else {
            listOf(rootDir)
        }
        return starts.asSequence()
            .flatMap { start -> start.walkTopDown().onEnter { !it.name.startsWith(".") } }
            .filter { it.isFile && Unpacker.typeOf(it) != null }
            .map { file ->
                ArchiveItem(
                    path = file.absolutePath,
                    name = file.name,
                    creator = layout.creatorOf(file),
                    folder = layout.segmentsUnderRoot(file.parentFile ?: rootDir).orEmpty().joinToString("/"),
                    size = file.length(),
                    modified = file.lastModified(),
                )
            }
            .sortedWith(compareBy<ArchiveItem, String?>(nullsLast(NaturalOrder)) { it.creator }
                .thenBy(NaturalOrder) { it.folder }
                .thenBy(NaturalOrder) { it.name })
            .toList()
    }

    /** The ledger first (it changes without the file changing), then the remembered header check. */
    private fun statusOf(item: ArchiveItem): ArchiveStatus =
        if (service.ledger.isDone(item.path, item.size)) ArchiveStatus.DONE
        else service.checks.statusOf(File(item.path), item.size, item.modified)
}
