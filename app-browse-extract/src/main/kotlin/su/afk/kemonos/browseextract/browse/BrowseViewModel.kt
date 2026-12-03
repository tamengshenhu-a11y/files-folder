package su.afk.kemonos.browseextract.browse

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import su.afk.kemonos.browseextract.files.ARRIVALS_EVERY_MS
import su.afk.kemonos.pawchive.archive.PawDownloadFinisher
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import su.afk.kemonos.browseextract.extract.ArchiveStatus
import su.afk.kemonos.browseextract.extract.ExtractService
import su.afk.kemonos.browseextract.extract.Unpacker
import su.afk.kemonos.browseextract.files.DownloadRoot
import su.afk.kemonos.browseextract.files.EarlierPlace
import su.afk.kemonos.browseextract.files.Entry
import su.afk.kemonos.browseextract.files.FormatFamily
import su.afk.kemonos.browseextract.files.ListFilter
import su.afk.kemonos.browseextract.files.Listing
import su.afk.kemonos.browseextract.files.RootLayout
import su.afk.kemonos.browseextract.files.SortKey
import su.afk.kemonos.browseextract.files.SortOrder
import su.afk.kemonos.browseextract.files.ViewMode
import su.afk.kemonos.browseextract.files.ViewModes
import su.afk.kemonos.browseextract.files.ViewRule
import kotlinx.serialization.json.Json
import su.afk.kemonos.browseextract.ui.TileBadge
import java.io.File
import javax.inject.Inject

data class ViewerState(val paths: List<String>, val start: Int)

/**
 * Files lying directly in a folder, shown as a strip under its row.
 * @param more how many of its files did not fit in the strip.
 */
/** [reversed]: [files] are the folder's last ones, last first (the order they were made in, not the switch now). */
data class FolderPreview(val files: List<Entry>, val more: Int, val reversed: Boolean = false)

data class BrowseState(
    val hasAccess: Boolean = true,
    val rootPath: String = "",
    val rootName: String = "",
    /** Folders below the root, outermost first. Empty = the root itself. */
    val path: List<String> = emptyList(),
    val loading: Boolean = true,
    val missingRoot: Boolean = false,
    val entries: List<Entry> = emptyList(),
    val totalInFolder: Int = 0,
    val extensions: List<Pair<String, Int>> = emptyList(),
    val order: SortOrder = SortOrder(),
    val filter: ListFilter = ListFilter(),
    /** Tiles instead of a list, for the folder on screen. */
    val grid: Boolean = false,
    /** The current folder's choice was set for everything below it too. */
    val gridBelow: Boolean = false,
    val badges: Map<String, TileBadge> = emptyMap(),
    /** Folder path -> its own files; only folders that hold files directly. */
    val previews: Map<String, FolderPreview> = emptyMap(),
    val leftInDownloads: Int = 0,
    val viewer: ViewerState? = null,
    /** Downloads go to the top of storage; its top level shows download folders only. */
    val atStorageRoot: Boolean = false,
    /** Earlier save locations that still hold files (shown at the top level only). */
    val earlier: List<EarlierPlace> = emptyList(),
    /** Open folder picker for the top level: name -> shown. */
    val topChoices: List<Pair<String, Boolean>>? = null,
    /** One-line result of a move, shown until dismissed. */
    val notice: String? = null,
    /** Free bytes on the storage the save folder is on; -1 until read. */
    val freeBytes: Long = -1,
    val totalBytes: Long = -1,
    /** The strip under each folder shows its files last first. */
    val previewReversed: Boolean = false,
    /** Bytes in the save folder (at the top of storage: in the download folders); -1 until counted. */
    val folderBytes: Long = -1,
    /** Every folder's strip is in: the rows have their final height, and a kept position can be put back. */
    val previewsReady: Boolean = false,
)

/**
 * The Browse menu: folders and files under the download root, never above it.
 *
 * Sort order stays as chosen between launches; list or tiles is remembered per
 * folder (see [ViewModes]). The filter stays while moving between folders, so
 * narrowing to .psd works across creators.
 */
@HiltViewModel
class BrowseViewModel @Inject constructor(
    @param:ApplicationContext context: Context,
    private val root: DownloadRoot,
    private val extract: ExtractService,
    private val finisher: PawDownloadFinisher,
) : ViewModel() {

    private val prefs = context.getSharedPreferences("browse", Context.MODE_PRIVATE)

    /** Scroll positions of every folder's list and strip, kept across launches. */
    val scrollMemory = su.afk.kemonos.ui.scroll.AppScrollMemory.get(context)
    private val _state = MutableStateFlow(
        BrowseState(
            order = SortOrder(
                key = prefs.getString(KEY_SORT, null)?.let { runCatching { SortKey.valueOf(it) }.getOrNull() } ?: SortKey.NAME,
                ascending = prefs.getBoolean(KEY_ASC, true),
            ),
            previewReversed = prefs.getBoolean(KEY_PREVIEW_REVERSED, false),
        )
    )
    val state: StateFlow<BrowseState> = _state.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true }
    private var viewModes: ViewModes = loadViewModes()

    private var layout: RootLayout? = null
    @Volatile private var raw: List<Entry> = emptyList()
    private val sizes = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var detailJob: Job? = null
    private var previewJob: Job? = null
    private var loadJob: Job? = null
    private var surroundJob: Job? = null
    /** When Download and the earlier places were last looked at (elapsed time); 0 = never. */
    @Volatile private var leftoversAt = 0L
    @Volatile private var earlierAt = 0L

    init {
        viewModelScope.launch {
            root.layout.collect { next ->
                val rootChanged = layout?.root != next.root
                layout = next
                if (rootChanged) _state.update { it.copy(path = emptyList()) }
                reload(lookAround = rootChanged)
            }
        }
        viewModelScope.launch {
            extract.changes.drop(1).collect {
                sizes.clear()
                reload()
            }
        }
        /**
         * Downloads arriving in the save folder while this is open: counts,
         * sizes and folder strips update as they come, not only when the
         * screen is re-entered — quietly ([refreshForArrivals]).
         */
        viewModelScope.launch {
            finisher.arrivals.collect { file -> synchronized(arrived) { arrived += file } }
        }
        viewModelScope.launch {
            while (true) {
                delay(ARRIVALS_EVERY_MS)
                val batch = synchronized(arrived) { arrived.toList().also { arrived.clear() } }
                if (batch.isNotEmpty()) refreshForArrivals(batch)
            }
        }
    }

    /** Files that reached the save folder since the last look ([refreshForArrivals]). */
    private val arrived = HashSet<File>()
    private var quietJob: Job? = null

    /**
     * Brings the folder on screen up to date with files that just arrived,
     * without the full reload: that showed the loading bar, blanked folder sizes
     * and rebuilt every folder strip from nothing, so a folder being looked at
     * flickered with every download. Here nothing is cleared first — the list
     * is read again and only what the new files touched is worked out again.
     * Files elsewhere leave the screen alone.
     */
    private fun refreshForArrivals(files: List<File>) {
        val current = layout ?: return
        if (loadJob?.isActive == true || quietJob?.isActive == true) {
            /** A load is under way and may have read the folder before these came: look again next time. */
            synchronized(arrived) { arrived += files }
            return
        }
        val path = _state.value.path
        val folder = folderOf(current.root, path).absolutePath
        val touched = files.filter { it.absolutePath.startsWith(folder + File.separator) }
        if (touched.isEmpty()) return
        quietJob = viewModelScope.launch {
            val listed = withContext(Dispatchers.IO) { listShown(current, path) }
            if (_state.value.path != path) return@launch
            val before = raw.associateBy { it.path }
            raw = listed
            publish()
            /** Folders on screen that hold one of the new files: their totals and strips change. */
            val changed = listed.filter { entry ->
                entry.isDirectory && touched.any { it.absolutePath.startsWith(entry.path + File.separator) }
            }
            withContext(Dispatchers.IO) {
                changed.forEach { dir ->
                    val mine = touched.filter { it.absolutePath.startsWith(dir.path + File.separator) }
                    val known = sizes[dir.path]
                    /**
                     * A picture or video just adds its size: a big creator's
                     * folder is not walked again every few seconds. An archive
                     * may have been unpacked and deleted — that folder is counted
                     * anew.
                     */
                    sizes[dir.path] = if (known != null && mine.all { it.isFile && Unpacker.typeOf(it) == null }) {
                        known + mine.sumOf { it.length() }
                    } else {
                        File(dir.path).walkTopDown().filter { it.isFile }.sumOf { it.length() }
                    }
                }
            }
            publish()
            refreshPreviews(changed)
            /** New archives lying right here get their lock or check mark. */
            val newArchives = listed.filter { it.family == FormatFamily.ARCHIVE && before[it.path] == null }
            if (newArchives.isNotEmpty()) {
                val badges = withContext(Dispatchers.IO) { newArchives.associate { it.path to badgeOf(it) } }
                _state.update { it.copy(badges = it.badges + badges) }
            }
        }
    }

    /** The strips of these folders only, merged into the ones already shown. */
    private suspend fun refreshPreviews(folders: List<Entry>) {
        if (folders.isEmpty()) return
        val order = _state.value.order
        val formats = ListFilter(extensions = _state.value.filter.extensions)
        val fresh = withContext(Dispatchers.IO) {
            folders.associate { folder ->
                val files = Listing.arrange(list(File(folder.path)).filter { !it.isDirectory }, order, formats)
                folder.path to files.takeIf { it.isNotEmpty() }?.let { previewOf(it) }
            }
        }
        _state.update { s ->
            val next = HashMap(s.previews)
            fresh.forEach { (key, preview) -> if (preview == null) next.remove(key) else next[key] = preview }
            s.copy(previews = next)
        }
    }

    /** The folder's entries as shown: at the top of storage, download folders only. */
    private fun listShown(current: RootLayout, path: List<String>): List<Entry> {
        val all = list(folderOf(current.root, path))
        return if (path.isEmpty() && current.atStorageRoot) all.filter { root.isShownAtTop(current, File(it.path)) } else all
    }

    /** Called when the screen comes back: access may have been granted, files may have arrived. */
    fun onResume() {
        /** Downloads that arrived meanwhile may have made a new creator folder at the top. */
        root.topFolders.forgetDetection()
        reload(lookAround = true)
        /** Downloads that finished before access was granted are still in the app's own folder. */
        viewModelScope.launch {
            val moved = withContext(Dispatchers.IO) { root.settleStaged() }
            if (moved > 0) reload(lookAround = true)
        }
    }

    fun openTopChoices() {
        viewModelScope.launch {
            val choices = withContext(Dispatchers.IO) { root.topCandidates() }
            _state.update { it.copy(topChoices = choices) }
        }
    }

    fun setTopShown(name: String, shown: Boolean) {
        root.topFolders.setShown(name, shown)
        _state.update { s -> s.copy(topChoices = s.topChoices?.map { if (it.first == name) name to shown else it }) }
    }

    fun closeTopChoices() {
        _state.update { it.copy(topChoices = null) }
        reload()
    }

    fun moveEarlier(places: List<EarlierPlace>) {
        if (places.isEmpty()) return
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                root.moveEarlier(places).also {
                    /** Unpacked-archive marks follow the archives to their new folder. */
                    places.forEach { place -> extract.ledger.rebase(place.from.absolutePath, place.into.absolutePath) }
                }
            }
            _state.update {
                it.copy(
                    notice = buildString {
                        append("${report.moved} 個のファイルを ${it.rootName} へ移しました。")
                        if (report.renamed > 0) append("同じ名前の別のファイルがあった ${report.renamed} 個は「(2)」を付けて移しました。")
                    },
                )
            }
            reload(lookAround = true)
        }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    /**
     * Lists the folder on screen, then fills in what is around it.
     *
     * @param lookAround look at Download and the earlier save places again even
     *        if that was done a moment ago. Both walk folders outside the root,
     *        so plain moves between folders reuse what was found for a minute.
     */
    fun reload(lookAround: Boolean = false) {
        val current = layout ?: return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val access = withContext(Dispatchers.IO) { root.hasAccess() }
            _state.update {
                it.copy(
                    hasAccess = access,
                    rootPath = current.root.absolutePath,
                    rootName = if (current.atStorageRoot) "ストレージ" else current.root.name,
                    atStorageRoot = current.atStorageRoot,
                )
            }
            if (!access) {
                _state.update { it.copy(loading = false, entries = emptyList()) }
                /** Free space can still be read without access; nothing else around can. */
                val space = withContext(Dispatchers.IO) { storageSpace(current.root) }
                _state.update { it.copy(freeBytes = space.first, totalBytes = space.second) }
                return@launch
            }
            _state.update { it.copy(loading = true) }
            val wanted = _state.value.path
            val (path, listed, missing) = withContext(Dispatchers.IO) {
                val path = existingPath(current.root, wanted)
                /** At the top of storage only download folders: not Android, DCIM or other apps' folders. */
                Triple(path, listShown(current, path), !current.root.isDirectory)
            }
            raw = listed
            _state.update { it.withPath(path).copy(missingRoot = missing, loading = false) }
            publish()
            loadPreviews(listed)
            loadDetails(listed)
            loadSurroundings(current, atTop = path.isEmpty(), force = lookAround)
        }
    }

    /**
     * Free space, files left in Download and earlier save places: after the
     * list, so a slow look at other folders never holds it up.
     */
    private fun loadSurroundings(current: RootLayout, atTop: Boolean, force: Boolean) {
        surroundJob?.cancel()
        surroundJob = viewModelScope.launch(Dispatchers.IO) {
            val space = storageSpace(current.root)
            _state.update { it.copy(freeBytes = space.first, totalBytes = space.second) }
            val now = android.os.SystemClock.elapsedRealtime()
            /** Counting every file takes a few seconds on a phone with thousands: not more than once a minute. */
            if (force || usageAt == 0L || now - usageAt > LOOK_AROUND_MS || usageRoot != current.root.absolutePath) {
                val bytes = folderUsage(current)
                usageAt = now
                usageRoot = current.root.absolutePath
                _state.update { it.copy(folderBytes = bytes) }
            }
            if (force || leftoversAt == 0L || now - leftoversAt > LOOK_AROUND_MS) {
                val left = root.leftInDownloads()
                leftoversAt = now
                _state.update { it.copy(leftInDownloads = left) }
            }
            /** Looked for at the top level only: it scans the top of storage. */
            if (atTop && (force || earlierAt == 0L || now - earlierAt > LOOK_AROUND_MS)) {
                val earlier = root.earlierPlaces()
                earlierAt = now
                _state.update { it.copy(earlier = earlier) }
            }
        }
    }

    fun open(entry: Entry) {
        if (entry.isDirectory) {
            _state.update { it.moveTo(it.path + entry.name) }
            reload()
            return
        }
        if (entry.family == FormatFamily.IMAGE || entry.family == FormatFamily.GIF) {
            val pictures = _state.value.entries.filter { it.family == FormatFamily.IMAGE || it.family == FormatFamily.GIF }
            _state.update {
                it.copy(viewer = ViewerState(pictures.map(Entry::path), pictures.indexOfFirst { p -> p.path == entry.path }.coerceAtLeast(0)))
            }
        }
    }

    fun closeViewer() = _state.update { it.copy(viewer = null) }

    /** Up one folder. false at the root, so the system back can leave the app. */
    fun up(): Boolean {
        if (_state.value.path.isEmpty()) return false
        _state.update { it.moveTo(it.path.dropLast(1)) }
        reload()
        return true
    }

    /** Jump to a breadcrumb: 0 is the root. */
    fun goTo(depth: Int) {
        if (depth >= _state.value.path.size) return
        _state.update { it.moveTo(it.path.take(depth)) }
        reload()
    }

    /** Opens a folder from elsewhere, such as the result of an unpack. */
    fun show(folder: File) {
        val segments = layout?.segmentsUnderRoot(folder) ?: return
        _state.update { it.moveTo(segments).copy(viewer = null) }
        reload()
    }

    fun setSort(key: SortKey) {
        val current = _state.value.order
        /** Picking the key that is already on flips the direction, like a column header. */
        val next = if (current.key == key) current.copy(ascending = !current.ascending)
        else SortOrder(key, ascending = key == SortKey.NAME || key == SortKey.FORMAT)
        saveOrder(next)
    }

    fun setDirection(ascending: Boolean) = saveOrder(_state.value.order.copy(ascending = ascending))

    fun toggleExtension(ext: String) {
        _state.update {
            val set = it.filter.extensions
            it.copy(filter = it.filter.copy(extensions = if (ext in set) set - ext else set + ext))
        }
        publish()
        loadPreviews(raw)
    }

    fun setQuery(query: String) {
        _state.update { it.copy(filter = it.filter.copy(query = query)) }
        publish()
    }

    fun clearFilter() {
        _state.update { it.copy(filter = ListFilter()) }
        publish()
        loadPreviews(raw)
    }

    /**
     * List or tiles for the folder on screen.
     * @param below also for every folder under it, replacing their own choices.
     */
    fun setView(mode: ViewMode, below: Boolean) {
        val path = _state.value.path
        viewModes = if (below) viewModes.setBelow(path, mode) else viewModes.setHere(path, mode)
        val rules = viewModes.rules.values.toList()
        prefs.edit().putString(KEY_VIEW_MODES, json.encodeToString(rules)).apply()
        _state.update { it.withPath(path) }
    }

    /**
     * A file tapped in a folder's preview strip. Pictures open in the viewer
     * with all of that folder's pictures, in the list's order.
     */
    fun openPreview(folderPath: String, file: Entry) {
        if (file.family != FormatFamily.IMAGE && file.family != FormatFamily.GIF) return
        viewModelScope.launch {
            val pictures = withContext(Dispatchers.IO) {
                Listing.arrange(list(File(folderPath)), _state.value.order, ListFilter())
                    .filter { it.family == FormatFamily.IMAGE || it.family == FormatFamily.GIF }
            }
            val start = pictures.indexOfFirst { it.path == file.path }.coerceAtLeast(0)
            _state.update { it.copy(viewer = ViewerState(pictures.map(Entry::path), start)) }
        }
    }

    fun moveLeftovers() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { root.moveLeftovers() }
            reload(lookAround = true)
        }
    }

    /**
     * The strip under a folder: its first [PREVIEW_LIMIT] files in the list's
     * order, or — reversed — its last ones, last first. Only the strip; the
     * list itself keeps its order.
     */
    private fun previewOf(files: List<Entry>): FolderPreview {
        val reversed = _state.value.previewReversed
        val shown = if (reversed) files.asReversed() else files
        return FolderPreview(shown.take(PREVIEW_LIMIT), (files.size - PREVIEW_LIMIT).coerceAtLeast(0), reversed)
    }

    fun setPreviewReversed(reversed: Boolean) {
        if (_state.value.previewReversed == reversed) return
        prefs.edit().putBoolean(KEY_PREVIEW_REVERSED, reversed).apply()
        _state.update { it.copy(previewReversed = reversed) }
        loadPreviews(raw)
    }

    private fun saveOrder(order: SortOrder) {
        prefs.edit().putString(KEY_SORT, order.key.name).putBoolean(KEY_ASC, order.ascending).apply()
        _state.update { it.copy(order = order) }
        publish()
        loadPreviews(raw)
    }

    private fun BrowseState.withPath(path: List<String>) = copy(
        path = path,
        grid = viewModes.modeFor(path) == ViewMode.GRID,
        gridBelow = viewModes.appliesBelow(path),
    )

    /** Leaving for another folder: clear what belonged to this one right away. */
    private fun BrowseState.moveTo(path: List<String>) =
        withPath(path).copy(entries = emptyList(), previews = emptyMap(), badges = emptyMap(), loading = true, previewsReady = false)

    /**
     * Up to [PREVIEW_LIMIT] files lying directly in each folder, in the list's
     * order and format filter. Folders that only hold other folders get none.
     */
    private fun loadPreviews(listed: List<Entry>) {
        previewJob?.cancel()
        val order = _state.value.order
        val formats = ListFilter(extensions = _state.value.filter.extensions)
        previewJob = viewModelScope.launch(Dispatchers.IO) {
            val previews = LinkedHashMap<String, FolderPreview>()
            var last = 0L
            listed.filter { it.isDirectory }.forEach { folder ->
                if (!isActive) return@launch
                val files = Listing.arrange(list(File(folder.path)).filter { !it.isDirectory }, order, formats)
                if (files.isNotEmpty()) {
                    previews[folder.path] = previewOf(files)
                }
                val now = System.currentTimeMillis()
                if (now - last > 150) {
                    last = now
                    val snapshot = HashMap(previews)
                    _state.update { it.copy(previews = snapshot) }
                }
            }
            val done = HashMap(previews)
            _state.update { it.copy(previews = done, previewsReady = true) }

            val badges = HashMap<String, TileBadge>()
            done.values.flatMap { it.files }.filter { it.family == FormatFamily.ARCHIVE }.forEach { entry ->
                if (!isActive) return@launch
                badges[entry.path] = badgeOf(entry)
            }
            if (badges.isNotEmpty()) _state.update { it.copy(badges = it.badges + badges) }
        }
    }

    /** Lock or check for an archive: from the ledger, else a look at its headers (remembered). */
    private fun badgeOf(entry: Entry): TileBadge {
        val file = File(entry.path)
        return when {
            extract.ledger.isDone(entry.path, entry.size) -> TileBadge.DONE
            Unpacker.typeOf(file) == null -> TileBadge.NONE
            extract.checks.statusOf(file, entry.size, entry.modified) == ArchiveStatus.LOCKED -> TileBadge.LOCKED
            else -> TileBadge.NONE
        }
    }

    /** The old app-wide switch becomes a rule on the root that covers everything. */
    private fun loadViewModes(): ViewModes {
        val stored = prefs.getString(KEY_VIEW_MODES, null)
        if (stored != null) {
            val rules = runCatching { json.decodeFromString<List<ViewRule>>(stored) }.getOrDefault(emptyList())
            return ViewModes(rules.associateBy { it.path })
        }
        return if (prefs.getBoolean(KEY_GRID, false)) ViewModes().setBelow(emptyList(), ViewMode.GRID) else ViewModes()
    }

    private fun publish() {
        val s = _state.value
        val withSizes = raw.map { entry ->
            if (entry.isDirectory) entry.copy(size = sizes[entry.path] ?: -1L) else entry
        }
        _state.update {
            it.copy(
                entries = Listing.arrange(withSizes, s.order, s.filter),
                totalInFolder = raw.size,
                extensions = Listing.extensionsIn(raw),
            )
        }
    }

    /**
     * Folder totals and archive states, filled in after the list is on screen.
     * Both read the disk, and a creator folder can hold thousands of files.
     */
    private fun loadDetails(listed: List<Entry>) {
        detailJob?.cancel()
        detailJob = viewModelScope.launch(Dispatchers.IO) {
            val badges = HashMap<String, TileBadge>()
            listed.filter { it.family == FormatFamily.ARCHIVE }.forEach { entry ->
                if (!isActive) return@launch
                badges[entry.path] = badgeOf(entry)
            }
            /** Merged: the preview job adds the notches of archives shown in folder strips. */
            _state.update { it.copy(badges = it.badges + badges) }

            val folders = listed.filter { it.isDirectory && !sizes.containsKey(it.path) }
            var lastPublish = 0L
            folders.forEach { folder ->
                if (!isActive) return@launch
                sizes[folder.path] = File(folder.path).walkTopDown().filter { it.isFile }.sumOf { it.length() }
                val now = System.currentTimeMillis()
                if (now - lastPublish > 250) {
                    lastPublish = now
                    publish()
                }
            }
            publish()
        }
    }

    private fun list(dir: File): List<Entry> =
        dir.listFiles().orEmpty()
            .filter { !it.name.startsWith(".") && !it.name.endsWith(Unpacker.PARTIAL_SUFFIX) }
            .map { file ->
                val isDir = file.isDirectory
                Entry(
                    path = file.absolutePath,
                    name = file.name,
                    isDirectory = isDir,
                    size = if (isDir) -1L else file.length(),
                    modified = file.lastModified(),
                    childCount = if (isDir) file.list()?.count { !it.startsWith(".") } ?: 0 else -1,
                )
            }

    private fun folderOf(root: File, path: List<String>): File =
        path.fold(root) { dir, name -> File(dir, name) }

    /** A folder that was deleted or unpacked away while away: fall back to the nearest one left. */
    private fun existingPath(root: File, path: List<String>): List<String> {
        var kept = path
        while (kept.isNotEmpty() && !folderOf(root, kept).isDirectory) kept = kept.dropLast(1)
        return kept
    }

    private companion object {
        const val KEY_SORT = "sort"
        const val KEY_ASC = "asc"
        const val KEY_PREVIEW_REVERSED = "preview_reversed"
        /** Before view modes were per folder; read once to carry the choice over. */
        const val KEY_GRID = "grid"
        const val KEY_VIEW_MODES = "view_modes"
        const val PREVIEW_LIMIT = 20
        /** How long a look at Download and the earlier places is reused while moving between folders. */
        const val LOOK_AROUND_MS = 60_000L
    }

    @Volatile private var usageAt = 0L
    @Volatile private var usageRoot: String? = null

    /** What the save folder holds, in bytes: at the top of storage, the download folders shown there. */
    private fun folderUsage(current: RootLayout): Long = runCatching {
        val starts = if (current.atStorageRoot) {
            current.root.listFiles().orEmpty().filter { root.isShownAtTop(current, it) }
        } else {
            listOf(current.root)
        }
        starts.sumOf { start -> start.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
    }.getOrDefault(-1L)

    /** (free, total) bytes of the volume holding [dir], or (-1, -1) when unreadable. */
    private fun storageSpace(dir: File): Pair<Long, Long> = runCatching {
        val existing = generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() } ?: return@runCatching -1L to -1L
        val stat = android.os.StatFs(existing.absolutePath)
        stat.availableBytes to stat.totalBytes
    }.getOrDefault(-1L to -1L)
}