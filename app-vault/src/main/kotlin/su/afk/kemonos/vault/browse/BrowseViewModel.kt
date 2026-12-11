package su.afk.kemonos.vault.browse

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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import su.afk.kemonos.vault.extract.ExtractService
import su.afk.kemonos.vault.files.Entry
import su.afk.kemonos.vault.files.FormatFamily
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.LevelSettings
import su.afk.kemonos.vault.files.LevelStore
import su.afk.kemonos.vault.files.ListFilter
import su.afk.kemonos.vault.files.Listing
import su.afk.kemonos.vault.files.RootLayout
import su.afk.kemonos.vault.files.SortKey
import su.afk.kemonos.vault.files.SortOrder
import su.afk.kemonos.vault.files.VaultPaths
import su.afk.kemonos.vault.files.VaultRoot
import su.afk.kemonos.vault.files.ViewMode
import su.afk.kemonos.vault.files.ViewModes
import su.afk.kemonos.vault.files.ViewRule
import su.afk.kemonos.vault.store.SyncState
import su.afk.kemonos.vault.store.UploadProgress
import su.afk.kemonos.vault.store.VaultCache
import su.afk.kemonos.vault.store.VaultTree
import su.afk.kemonos.vault.store.VaultUploader
import su.afk.kemonos.vault.ui.TileBadge
import java.io.File
import javax.inject.Inject

data class ViewerState(val paths: List<String>, val start: Int)

/**
 * A folder's own files, one full size at a time (投稿階層).
 *
 * @param level the level the files are on: its sort and filter order them.
 * @param current the file on screen; kept through a new sort or filter.
 * @param extensions formats in the folder, with counts, for the filter chips.
 * @param total the folder's own files before the filter.
 * @param fromGrid opened from the folder's tiles, not from the strip under its row.
 */
data class PostViewerState(
    val folderPath: String,
    val folderName: String,
    val level: Level,
    val files: List<Entry>,
    val current: String,
    val extensions: List<Pair<String, Int>>,
    val total: Int,
    val fromGrid: Boolean,
    /** Which files of the folder: its own, a post with its zips expanded, or one zip of a post. */
    val scope: PostScope = PostScope.Own,
) {
    val index: Int get() = files.indexOfFirst { it.path == current }.coerceAtLeast(0)
}

/** The file the post viewer ended on, brought into view where it was opened from. */
data class PostFocus(val folderPath: String, val file: String, val fromGrid: Boolean)

/**
 * Files lying directly in a folder, shown as a strip under its row.
 * @param more how many of its files did not fit in the strip.
 * @param reversed [files] are the folder's last ones, last first.
 * @param tag what the strip shows ([PostZips.memoryTag]): its scroll position is kept apart.
 */
data class FolderPreview(val files: List<Entry>, val more: Int, val reversed: Boolean = false, val tag: String = "")

data class BrowseState(
    /** The vault is open on this phone and its index is read. */
    val open: Boolean = false,
    val rootPath: String = VaultPaths.ROOT.path,
    val rootName: String = VaultPaths.ROOT.name,
    /** Folders below the vault root, outermost first. Empty = the root itself. */
    val path: List<String> = emptyList(),
    val loading: Boolean = true,
    val entries: List<Entry> = emptyList(),
    val totalInFolder: Int = 0,
    val extensions: List<Pair<String, Int>> = emptyList(),
    /** The level listed here (作者, 投稿, ファイル …) and every level's sort and filter. */
    val level: Level = Level.CREATOR,
    val levels: LevelSettings = LevelSettings(),
    val presentLevels: List<Level> = Level.entries.toList(),
    /** Tiles instead of a list, for the folder on screen. */
    val grid: Boolean = false,
    /** The current folder's choice was set for everything below it too. */
    val gridBelow: Boolean = false,
    val badges: Map<String, TileBadge> = emptyMap(),
    /** Folder path -> its own files; only folders that hold files directly. */
    val previews: Map<String, FolderPreview> = emptyMap(),
    val viewer: ViewerState? = null,
    /** One-line result, shown until dismissed. */
    val notice: String? = null,
    /** Drive id of a folder the notice is about (one Drive kept): it can be opened in Drive from there. */
    val noticeFolder: String? = null,
    /** The strip under each folder shows its files last first. */
    val previewReversed: Boolean = false,
    /** Bytes in the vault (plain sizes); -1 until the index is read. */
    val vaultBytes: Long = -1,
    val vaultFiles: Int = 0,
    val sync: SyncState = SyncState(),
    val upload: UploadProgress = UploadProgress(),
    /** Every folder's strip is in: the rows have their final height, and a kept position can be put back. */
    val previewsReady: Boolean = false,
    val postViewer: PostViewerState? = null,
    /** Tiles to a row inside a post (2–4), set by pinching; one choice for every post. */
    val postColumns: Int = PostColumns.DEFAULT,
    val postFocus: PostFocus? = null,
    /** How the zips of a post show: expanded into it, or behind a button each ([ZipView]). */
    val zipView: ZipView = ZipView.DEFAULT,
    /** Post path -> its zips, for the buttons beside its name (投稿階層, [ZipView.BUTTONS]). */
    val postZips: Map<String, List<PostZip>> = emptyMap(),
    /** Post path -> the zip shown for it instead of its own files ([ZipView.BUTTONS]). */
    val zipShown: Map<String, String> = emptyMap(),
    /** Inside a post (ファイル階層): its zips, for the switch above its tiles ([ZipView.BUTTONS]). */
    val hereZips: List<PostZip> = emptyList(),
    /** What the folder on screen lists: its own items, or (inside a post) its files with the zips' ones. */
    val hereScope: PostScope = PostScope.Own,
) {
    /** The zip setting matters where posts are listed and inside a post. */
    val zipViewApplies: Boolean get() = level == Level.POST || level == Level.FILES
    val order: SortOrder get() = levels[level].order
    val filter: ListFilter get() = levels[level].filter
}

/**
 * The Browse menu: the vault on Google Drive, as folders and files.
 *
 * Names come from the index (decrypted on the phone); pictures from the small
 * picture kept in each encrypted file, or the file itself when it is opened.
 * Sort and filter are per level ([Level]), kept until changed; list or tiles
 * per folder ([ViewModes]).
 */
@HiltViewModel
class BrowseViewModel @Inject constructor(
    @param:ApplicationContext context: Context,
    private val root: VaultRoot,
    private val extract: ExtractService,
    private val cache: VaultCache,
    private val uploader: VaultUploader,
) : ViewModel() {

    private val prefs = context.getSharedPreferences("browse", Context.MODE_PRIVATE)
    private val levelStore = LevelStore(context, LevelStore.BROWSE)

    /** Scroll positions of every folder's list and strip, kept across launches. */
    val scrollMemory = su.afk.kemonos.ui.scroll.AppScrollMemory.get(context)

    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(
        BrowseState(
            previewReversed = prefs.getBoolean(KEY_PREVIEW_REVERSED, false),
            levels = levelStore.value,
            postColumns = PostColumns.clamp(prefs.getInt(KEY_POST_COLUMNS, PostColumns.DEFAULT)),
            zipView = ZipView.of(prefs.getString(KEY_ZIP_VIEW, null)),
            zipShown = loadZipShown(),
        )
    )
    val state: StateFlow<BrowseState> = _state.asStateFlow()

    private var viewModes: ViewModes = loadViewModes()

    private var layout: RootLayout? = null
    private var tree: VaultTree? = null
    @Volatile private var raw: List<Entry> = emptyList()
    /** What [raw] is: the folder it was listed from, and which of its files. */
    @Volatile private var rawPath: String = VaultPaths.ROOT.path
    @Volatile private var rawScope: PostScope = PostScope.Own
    private var loadJob: Job? = null
    private var previewJob: Job? = null
    /** Marks for the files listed here, and for the files in the folder previews: two jobs, each replaced by its own next run. */
    private var badgeJob: Job? = null
    private var previewBadgeJob: Job? = null
    /** The post viewer's folder, all of its own files: a new sort or filter needs no new listing. */
    private var postDirect: List<Entry> = emptyList()

    init {
        viewModelScope.launch {
            /**
             * While files go up the tree changes several times a second: the
             * list follows at most every [TREE_GAP_MS] (the newest tree each
             * time), so scrolling stays smooth. Moves of the person's own are
             * shown at once ([reload] from them).
             */
            combine(root.layout, root.index.tree) { l, t -> l to t }.conflate().collect { (l, t) ->
                val opened = tree == null && t != null
                layout = l
                tree = t
                _state.update { it.copy(open = t != null, presentLevels = Level.present(l.creatorDepth)) }
                reload()
                if (!opened) delay(TREE_GAP_MS)
            }
        }
        viewModelScope.launch { root.index.sync.collect { s -> _state.update { it.copy(sync = s) } } }
        viewModelScope.launch { uploader.progress.collect { p -> _state.update { it.copy(upload = p) } } }
        viewModelScope.launch {
            levelStore.settings.collect { levels ->
                _state.update { it.copy(levels = levels) }
                publish()
                refreshPostViewer(relist = false)
                loadPreviews(raw)
            }
        }
    }

    fun onResume() {
        /** Walks the whole outbox: off the main thread. */
        viewModelScope.launch(Dispatchers.IO) { uploader.refreshCounts() }
        reload()
    }

    /** Reads the whole vault from Drive again: changes made on another phone. */
    fun refreshFromDrive() {
        viewModelScope.launch { root.index.refresh() }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null, noticeFolder = null) }

    /** Lists the folder on screen from the index. */
    fun reload() {
        val current = layout ?: return
        val t = tree
        loadJob?.cancel()
        if (t == null) {
            raw = emptyList()
            _state.update { it.copy(loading = false, entries = emptyList(), previews = emptyMap()) }
            return
        }
        loadJob = viewModelScope.launch {
            val wanted = _state.value.path
            val here = withContext(Dispatchers.Default) {
                val path = t.existingPrefix(wanted)
                val scope = scopeAt(t, path)
                val zips = if (isPost(path) && _state.value.zipView == ZipView.BUTTONS) zipsIn(t, path) else emptyList()
                Here(path, scope, filesFor(t, path, scope), zips)
            }
            val path = here.path
            val listed = here.listed
            raw = listed
            rawPath = VaultPaths.pathOf(path)
            rawScope = here.scope
            val totals = withContext(Dispatchers.Default) { t.statsOf(t.rootId) }
            _state.update {
                it.withPath(path, current).copy(
                    loading = false,
                    vaultBytes = totals.bytes,
                    vaultFiles = totals.files,
                    hereScope = here.scope,
                    hereZips = here.zips,
                )
            }
            publish()
            refreshPostViewer(relist = true)
            loadPreviews(listed)
            loadBadges(listed, forPreviews = false)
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
        val segments = root.segmentsOf(folder) ?: return
        _state.update { it.moveTo(segments).copy(viewer = null, postViewer = null) }
        reload()
    }

    // ---- per-level sort and filter ---------------------------------------------------------

    fun setSort(key: SortKey) = levelStore.update(_state.value.level) { it.pick(key) }

    fun toggleExtension(ext: String) = levelStore.update(_state.value.level) { setting ->
        setting.copy(extensions = if (ext in setting.extensions) setting.extensions - ext else setting.extensions + ext)
    }

    fun setQuery(query: String) = levelStore.update(_state.value.level) { it.copy(query = query) }

    fun clearFilter() = levelStore.update(_state.value.level) { it.copy(extensions = emptySet(), query = "") }

    /** This level's sort and filter for every level under it too. */
    fun applyBelow() = levelStore.applyBelow(_state.value.level)

    fun resetLevel() = levelStore.reset(_state.value.level)

    /**
     * List or tiles for the folder on screen.
     * @param below also for every folder under it, replacing their own choices.
     */
    fun setView(mode: ViewMode, below: Boolean) {
        val path = _state.value.path
        viewModes = if (below) viewModes.setBelow(path, mode) else viewModes.setHere(path, mode)
        prefs.edit().putString(KEY_VIEW_MODES, json.encodeToString(viewModes.rules.values.toList())).apply()
        val current = layout ?: return
        _state.update { it.withPath(path, current) }
    }

    // ---- 投稿階層: a post's files, one full size at a time ----------------------------------

    /**
     * A file of [folderPath] tapped, in the post's tiles ([fromGrid]) or in the
     * strip under the folder's row: every file of the folder, in the order and
     * filter of their level, from [file] on.
     */
    fun openPostViewer(folderPath: String, file: Entry, fromGrid: Boolean) {
        if (file.isDirectory) return
        val t = tree ?: return
        val segments = VaultPaths.segments(folderPath) ?: return
        val level = levelAt(segments.size)
        /** A post: what its tiles and strip show, with its zips expanded or the zip chosen for it. */
        val scope = scopeAt(t, segments)
        val direct = filesFor(t, segments, scope).filter { !it.isDirectory }
        postDirect = direct
        val files = PostFiles.arrange(direct, _state.value.levels[level], mustShow = file.path, arrange = arrangerFor(scope, folderPath))
        _state.update {
            it.copy(
                postViewer = PostViewerState(
                    folderPath = folderPath,
                    folderName = segments.lastOrNull() ?: it.rootName,
                    level = level,
                    files = files,
                    current = file.path,
                    extensions = Listing.extensionsIn(direct),
                    total = direct.size,
                    fromGrid = fromGrid,
                    scope = scope,
                ),
                postFocus = null,
            )
        }
    }

    fun postViewerAt(path: String) = _state.update { s ->
        val v = s.postViewer
        if (v == null || v.current == path) s else s.copy(postViewer = v.copy(current = path))
    }

    /** Back to the posts (or the post's tiles), with the file it ended on in view there. */
    fun closePostViewer() = _state.update { s ->
        val v = s.postViewer ?: return@update s
        s.copy(postViewer = null, postFocus = PostFocus(v.folderPath, v.current, v.fromGrid))
    }

    fun postFocusShown() = _state.update { it.copy(postFocus = null) }

    fun setPostColumns(columns: Int) {
        val next = PostColumns.clamp(columns)
        if (next == _state.value.postColumns) return
        prefs.edit().putInt(KEY_POST_COLUMNS, next).apply()
        _state.update { it.copy(postColumns = next) }
    }

    /** The viewer's sort and filter: those of its files' level, the same as everywhere that level is shown. */
    private fun viewerLevel(): Level? = _state.value.postViewer?.level

    fun setViewerSort(key: SortKey) { viewerLevel()?.let { level -> levelStore.update(level) { it.pick(key) } } }

    fun toggleViewerExtension(ext: String) {
        viewerLevel()?.let { level ->
            levelStore.update(level) { setting ->
                setting.copy(extensions = if (ext in setting.extensions) setting.extensions - ext else setting.extensions + ext)
            }
        }
    }

    fun clearViewerFilter() { viewerLevel()?.let { level -> levelStore.update(level) { it.copy(extensions = emptySet(), query = "") } } }

    fun applyViewerBelow() { viewerLevel()?.let(levelStore::applyBelow) }

    fun resetViewerLevel() { viewerLevel()?.let(levelStore::reset) }

    /**
     * The viewer's files again, keeping the file on screen: after a new sort
     * or filter, or ([relist]) a change in the vault. Closed if its folder is gone.
     */
    private fun refreshPostViewer(relist: Boolean) {
        val v = _state.value.postViewer ?: return
        if (relist) {
            val t = tree ?: return
            val segments = VaultPaths.segments(v.folderPath) ?: return
            val zipGone = (v.scope as? PostScope.Zip)?.let { zip -> VaultPaths.segments(zip.path)?.let(t::folderAt) == null } == true
            if (t.folderAt(segments) == null || zipGone) {
                _state.update { if (it.postViewer?.folderPath == v.folderPath) it.copy(postViewer = null) else it }
                return
            }
            postDirect = filesFor(t, segments, v.scope).filter { !it.isDirectory }
        }
        val direct = postDirect
        /** A change in the vault keeps the file on screen there; a new filter of the person's own may take it away. */
        val files = PostFiles.arrange(
            direct,
            _state.value.levels[v.level],
            mustShow = if (relist) v.current else null,
            arrange = arrangerFor(v.scope, v.folderPath),
        )
        val next = v.copy(
            files = files,
            current = PostFiles.keep(v.files, v.current, files),
            extensions = Listing.extensionsIn(direct),
            total = direct.size,
        )
        if (next != v) _state.update { if (it.postViewer?.folderPath == v.folderPath) it.copy(postViewer = next) else it }
    }

    fun setPreviewReversed(reversed: Boolean) {
        if (_state.value.previewReversed == reversed) return
        prefs.edit().putBoolean(KEY_PREVIEW_REVERSED, reversed).apply()
        _state.update { it.copy(previewReversed = reversed) }
        loadPreviews(raw)
    }

    // ---- zips of a post ([ZipView]) --------------------------------------------------------

    /** Expanded into the post, or a button each: for every post, kept until changed. */
    fun setZipView(view: ZipView) {
        if (_state.value.zipView == view) return
        prefs.edit().putString(KEY_ZIP_VIEW, view.name).apply()
        _state.update { it.copy(zipView = view) }
        reload()
    }

    /**
     * A zip's button beside a post's name: the strip under the post shows that
     * zip; pressed again, the post's own files.
     */
    fun toggleZip(postPath: String, zipPath: String) =
        showZip(postPath, PostZips.toggle(_state.value.zipShown[postPath], zipPath))

    /**
     * Shows [zipPath] for the post (null: the post's own files) wherever the
     * post is shown: the strip under its row, its tiles and the viewer.
     */
    fun showZip(postPath: String, zipPath: String?) {
        if (!chooseZip(postPath, zipPath)) return
        if (VaultPaths.pathOf(_state.value.path) == postPath) reload() else loadPreviews(raw)
    }

    /** A zip's button on a post's tile: straight into the post, showing that zip. */
    fun openZip(post: Entry, zipPath: String) {
        chooseZip(post.path, zipPath)
        open(post)
    }

    /** Keeps the choice; false when it is the one already made. */
    private fun chooseZip(postPath: String, zipPath: String?): Boolean {
        val now = _state.value.zipShown
        val next = if (zipPath == null) now - postPath else now + (postPath to zipPath)
        if (next == now) return false
        prefs.edit().putString(KEY_ZIP_SHOWN, json.encodeToString(next)).apply()
        _state.update { it.copy(zipShown = next) }
        return true
    }

    private fun loadZipShown(): Map<String, String> {
        val stored = prefs.getString(KEY_ZIP_SHOWN, null) ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, String>>(stored) }.getOrDefault(emptyMap())
    }

    /** The folder at [path] is a post: what is in it is on the ファイル level. */
    private fun isPost(path: List<String>): Boolean = levelAt(path.size) == Level.FILES

    /** What the folder at [path] shows, by the zip setting; a chosen zip that is gone counts as none. */
    private fun scopeAt(t: VaultTree, path: List<String>): PostScope {
        val s = _state.value
        val post = isPost(path)
        val chosen = if (post && s.zipView == ZipView.BUTTONS) {
            s.zipShown[VaultPaths.pathOf(path)]?.takeIf { zip ->
                val zipSegments = VaultPaths.segments(zip)
                zipSegments != null && zipSegments.dropLast(1) == path && t.folderAt(zipSegments) != null
            }
        } else null
        return PostZips.scopeOf(s.zipView, post, chosen)
    }

    /** The items of [scope] at [path]: the folder's own (folders too), or files at any depth. */
    private fun filesFor(t: VaultTree, path: List<String>, scope: PostScope): List<Entry> = when (scope) {
        PostScope.Own -> list(t, path)
        PostScope.Expanded -> filesUnder(t, path)
        is PostScope.Zip -> VaultPaths.segments(scope.path)?.let { filesUnder(t, it) }.orEmpty()
    }

    private fun arrangerFor(scope: PostScope, folderPath: String): (List<Entry>, SortOrder, ListFilter) -> List<Entry> =
        { files, order, filter -> PostZips.arrangeIn(scope, folderPath, files, order, filter) }

    /** The zips of the post at [path], for its buttons. */
    private fun zipsIn(t: VaultTree, path: List<String>): List<PostZip> = zipsOf(t, list(t, path))

    private fun zipsOf(t: VaultTree, children: List<Entry>): List<PostZip> =
        PostZips.zipsOf(children) { folder ->
            VaultPaths.segments(folder.path)?.let(t::folderAt)?.let { t.statsOf(it).files } ?: 0
        }

    private class Here(val path: List<String>, val scope: PostScope, val listed: List<Entry>, val zips: List<PostZip>)

    /**
     * Moves a file or folder to the Drive trash (a file of a pack: deleted
     * from the pack). The notice says what went, what Drive kept and why.
     */
    fun trash(entry: Entry) {
        val node = root.nodeOf(entry.path) ?: return
        val packed = su.afk.kemonos.vault.crypto.VaultPack.splitId(node.id) != null
        val files = if (node.folder) root.index.tree.value?.filesUnder(node.id)?.map { it.id }.orEmpty() else listOf(node.id)
        viewModelScope.launch {
            /** A folder with much in it may go in pieces: say it is under way. */
            val under = launch {
                delay(TRASH_UNDER_WAY_MS)
                _state.update { it.copy(notice = "「${entry.name}」をゴミ箱へ移しています…", noticeFolder = null) }
            }
            val outcome = try {
                Result.success(root.index.trash(node.id))
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            under.cancel()
            val still = root.index.tree.value
            files.filter { still?.node(it) == null }.forEach { cache.forget(it) }
            val notice = outcome.fold(
                onSuccess = { TrashNotice.of(entry.name, packed, it) },
                onFailure = {
                    android.util.Log.w(TAG, "trash failed", it)
                    TrashNotice.failed(entry.name, it)
                },
            )
            outcome.getOrNull()?.takeIf { !it.complete }?.let { android.util.Log.w(TAG, "trash left ${it.left.size} folders", it.refusal) }
            val kept = outcome.getOrNull()?.left?.lastOrNull()?.id
            _state.update { it.copy(notice = notice, noticeFolder = kept) }
        }
    }

    private fun levelAt(depth: Int): Level = Level.at(depth, layout?.creatorDepth)

    private fun BrowseState.withPath(path: List<String>, current: RootLayout) = copy(
        path = path,
        level = Level.at(path.size, current.creatorDepth),
        grid = viewModes.modeFor(path) == ViewMode.GRID,
        gridBelow = viewModes.appliesBelow(path),
    )

    /** Leaving for another folder: clear what belonged to this one right away. */
    private fun BrowseState.moveTo(path: List<String>): BrowseState {
        /** The old folder's previews and marks must not land in the new one (they would also spoil its scroll position). */
        previewJob?.cancel()
        badgeJob?.cancel()
        previewBadgeJob?.cancel()
        val current = layout ?: return copy(path = path)
        return withPath(path, current).copy(entries = emptyList(), previews = emptyMap(), badges = emptyMap(), loading = true, previewsReady = false)
    }

    private fun publish() {
        val s = _state.value
        val listed = raw
        _state.update {
            it.copy(
                entries = PostZips.arrangeIn(rawScope, rawPath, listed, s.order, s.filter),
                totalInFolder = listed.size,
                extensions = Listing.extensionsIn(listed),
            )
        }
    }

    /**
     * Up to [PREVIEW_LIMIT] files lying directly in each folder, in the order
     * and format filter of the level they are on. Where the folders are posts,
     * the zip setting decides: the post with its zips expanded, or the zip
     * chosen with its button (and the buttons themselves).
     */
    private fun loadPreviews(listed: List<Entry>) {
        previewJob?.cancel()
        val t = tree ?: return
        val s = _state.value
        val inner = s.levels[levelAt(s.path.size + 1)]
        val formats = ListFilter(extensions = inner.extensions)
        /** The folders listed here are posts. */
        val posts = levelAt(s.path.size + 1) == Level.FILES
        previewJob = viewModelScope.launch(Dispatchers.Default) {
            val previews = HashMap<String, FolderPreview>()
            val zips = HashMap<String, List<PostZip>>()
            listed.filter { it.isDirectory }.forEach { folder ->
                if (!isActive) return@launch
                val segments = VaultPaths.segments(folder.path) ?: return@forEach
                val children = list(t, segments)
                val scope = if (!posts) PostScope.Own else when (s.zipView) {
                    ZipView.EXPAND -> PostScope.Expanded
                    ZipView.BUTTONS -> {
                        val buttons = zipsOf(t, children)
                        if (buttons.isNotEmpty()) zips[folder.path] = buttons
                        PostZips.shown(s.zipShown[folder.path], buttons)?.let { PostScope.Zip(it.path) } ?: PostScope.Own
                    }
                }
                val inScope = if (scope == PostScope.Own) children.filter { !it.isDirectory } else filesFor(t, segments, scope)
                val files = PostZips.arrangeIn(scope, folder.path, inScope, inner.order, formats)
                if (files.isNotEmpty()) previews[folder.path] = previewOf(files, PostZips.memoryTag(scope))
            }
            if (!isActive) return@launch
            var current = true
            _state.update {
                if (it.path != s.path) {
                    current = false
                    it
                } else {
                    current = true
                    it.copy(previews = previews, postZips = zips, previewsReady = true)
                }
            }
            if (!current) return@launch
            val shown = _state.value.entries
            prefetch(shown + shown.filter { it.isDirectory }.mapNotNull { previews[it.path] }.flatMap { it.files })
            loadBadges(previews.values.flatMap { it.files }, forPreviews = true)
        }
    }

    /**
     * Small pictures (and archive marks) of [entries], in the order shown,
     * fetched ahead: this folder's files, then its folders' previews.
     */
    private fun prefetch(entries: List<Entry>) {
        val ids = entries.asSequence()
            .filter { !it.isDirectory && it.wantsHead() }
            .mapNotNull { root.nodeOf(it.path)?.id }
            .toList()
        cache.prefetchHeads(ids)
    }

    private fun Entry.wantsHead(): Boolean =
        family == FormatFamily.IMAGE || family == FormatFamily.GIF || family == FormatFamily.VIDEO ||
            family == FormatFamily.ARCHIVE || su.afk.kemonos.vault.layers.LayerFiles.isLayeredName(name)

    private fun previewOf(files: List<Entry>, tag: String = ""): FolderPreview {
        val reversed = _state.value.previewReversed
        val shown = if (reversed) files.asReversed() else files
        return FolderPreview(shown.take(PREVIEW_LIMIT), (files.size - PREVIEW_LIMIT).coerceAtLeast(0), reversed, tag)
    }

    /**
     * Lock or check marks on archives: done from the unpack record, locked from
     * what the archive said when it was uploaded (kept in its encrypted head).
     */
    private fun loadBadges(entries: List<Entry>, forPreviews: Boolean) {
        val archives = entries.filter { it.family == FormatFamily.ARCHIVE }
        /** A new run replaces the last one of its kind: they used to pile up on every tree change during uploads. */
        if (forPreviews) previewBadgeJob?.cancel() else badgeJob?.cancel()
        if (archives.isEmpty()) return
        val path = _state.value.path
        val job = viewModelScope.launch(Dispatchers.IO) {
            archives.forEach { entry ->
                if (!isActive) return@launch
                val node = root.nodeOf(entry.path) ?: return@forEach
                val badge = when {
                    extract.ledger.isDone(node.id, node.size) -> TileBadge.DONE
                    cache.head(node.id)?.meta?.locked == true -> TileBadge.LOCKED
                    else -> TileBadge.NONE
                }
                if (badge != TileBadge.NONE) _state.update { if (it.path != path) it else it.copy(badges = it.badges + (entry.path to badge)) }
            }
        }
        if (forPreviews) previewBadgeJob = job else badgeJob = job
    }

    private fun list(t: VaultTree, path: List<String>): List<Entry> {
        val folder = t.folderAt(path) ?: return emptyList()
        return t.childrenOf(folder).map { node ->
            val stats = if (node.folder) t.statsOf(node.id) else null
            Entry(
                path = VaultPaths.pathOf(path + node.name),
                name = node.name,
                isDirectory = node.folder,
                size = stats?.bytes ?: node.size,
                modified = stats?.newest?.takeIf { it > 0 } ?: node.modified,
                childCount = if (node.folder) t.countIn(node.id) else -1,
            )
        }
    }

    /** Every file below the folder at [path], at any depth, with its vault path. */
    private fun filesUnder(t: VaultTree, path: List<String>): List<Entry> {
        val folder = t.folderAt(path) ?: return emptyList()
        val out = ArrayList<Entry>()
        fun walk(id: String, at: List<String>, depth: Int) {
            t.childrenOf(id).forEach { node ->
                if (node.folder) {
                    if (depth < MAX_DEPTH) walk(node.id, at + node.name, depth + 1)
                } else {
                    out += Entry(
                        path = VaultPaths.pathOf(at + node.name),
                        name = node.name,
                        isDirectory = false,
                        size = node.size,
                        modified = node.modified,
                    )
                }
            }
        }
        walk(folder, path, 0)
        return out
    }

    private fun loadViewModes(): ViewModes {
        val stored = prefs.getString(KEY_VIEW_MODES, null) ?: return ViewModes()
        val rules = runCatching { json.decodeFromString<List<ViewRule>>(stored) }.getOrDefault(emptyList())
        return ViewModes(rules.associateBy { it.path })
    }

    private companion object {
        const val KEY_PREVIEW_REVERSED = "preview_reversed"
        const val KEY_VIEW_MODES = "view_modes"
        const val KEY_POST_COLUMNS = "post_columns"
        const val KEY_ZIP_VIEW = "zip_view"
        const val KEY_ZIP_SHOWN = "zip_shown"
        /** Folders inside a zip, deep enough for any real archive. */
        const val MAX_DEPTH = 32
        const val PREVIEW_LIMIT = 20
        const val TREE_GAP_MS = 800L
        const val TRASH_UNDER_WAY_MS = 1_500L
        const val TAG = "PfileBrowse"
    }
}
