package su.afk.kemonos.vault.layers

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.files.VaultRoot
import su.afk.kemonos.vault.files.VaultPaths
import su.afk.kemonos.vault.files.Level
import su.afk.kemonos.vault.files.LevelSettings
import su.afk.kemonos.vault.files.LevelStore
import su.afk.kemonos.vault.files.SortKey
import su.afk.kemonos.vault.store.VaultCache
import su.afk.kemonos.vault.files.NaturalOrder
import su.afk.kemonos.vault.files.RootLayout
import java.io.File
import javax.inject.Inject

data class LayeredItem(
    val path: String,
    val name: String,
    val creator: String?,
    /** Folders below the download root, outermost first. */
    val folders: List<String>,
    val size: Long,
    val modified: Long,
) {
    val folder: String get() = folders.joinToString("/")
}

/**
 * A folder in the Edit list: one that has PSD or CLIP files somewhere inside.
 *
 * [preview]: its first files, from every folder below it (a post's PSDs
 * usually sit one folder further down, in the unpacked archive), shown under
 * its row like Browse's strip so a file opens without going in. [more]: the rest.
 */
data class LayerFolderEntry(
    val name: String,
    val path: List<String>,
    val files: Int,
    val modified: Long,
    val preview: List<LayeredItem> = emptyList(),
    val more: Int = 0,
)

/**
 * The folders right inside [path] that hold PSD or CLIP files somewhere below,
 * in name order, each with its first [limit] files (folder by folder, name
 * order) for the strip under its row.
 */
internal fun layerFoldersAt(items: List<LayeredItem>, path: List<String>, limit: Int): List<LayerFolderEntry> =
    items.filter { it.folders.size > path.size && it.folders.subList(0, path.size) == path }
        .groupBy { it.folders[path.size] }
        .map { (name, inside) ->
            val inOrder = inside.sortedWith(compareBy(NaturalOrder) { it.folder + "/" + it.name })
            LayerFolderEntry(
                name = name,
                path = path + name,
                files = inside.size,
                modified = inside.maxOf { it.modified },
                preview = inOrder.take(limit),
                more = (inside.size - limit).coerceAtLeast(0),
            )
        }
        .sortedWith(compareBy(NaturalOrder) { it.name })

/** One line of the layer list: top of the picture first, children indented under their folder. */
data class LayerRow(
    val id: Int,
    val name: String,
    val depth: Int,
    val isGroup: Boolean,
    val expanded: Boolean,
    /** Its own switch. */
    val on: Boolean,
    /** On, and every folder around it on too: it is in the picture. */
    val shown: Boolean,
    val note: String,
    val drawable: Boolean,
)

data class EditorState(
    val path: String,
    val name: String,
    val loading: Boolean = true,
    val error: String? = null,
    val limitation: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val rows: List<LayerRow> = emptyList(),
    val preview: ImageBitmap? = null,
    val painting: Boolean = false,
    val changed: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** Layers (not folders) in the picture / all of them. */
    val shownLayers: Int = 0,
    val totalLayers: Int = 0,
    /** Small pictures of the layers, as they are read. */
    val thumbs: Map<Int, ImageBitmap> = emptyMap(),
    /** 0..1 while saving. */
    val saving: Float? = null,
    val message: String? = null,
)

data class EditState(
    val loading: Boolean = true,
    val hasAccess: Boolean = true,
    val rootPath: String = "",
    val rootName: String = "",
    val items: List<LayeredItem> = emptyList(),
    val query: String = "",
    /** The folder shown, below the download root. Empty: the root, its creator folders. */
    val path: List<String> = emptyList(),
    /** What is in [path]: folders holding PSD/CLIP files, and the files right here. Search: every match. */
    val folders: List<LayerFolderEntry> = emptyList(),
    val files: List<LayeredItem> = emptyList(),
    val editor: EditorState? = null,
    /** Sort and filter per level, as in Browse; [level] is the one listed here. */
    val levels: LevelSettings = LevelSettings(),
    val level: Level = Level.CREATOR,
    val presentLevels: List<Level> = Level.entries.toList(),
    val extensions: List<Pair<String, Int>> = emptyList(),
)

/**
 * The Edit menu: PSD and CLIP files in the download folder, shown folder by
 * folder like Browse (creators, then their posts), and the layer switcher.
 *
 * Layers are only shown or hidden; the file itself is never written. What is
 * on screen can be saved as a PNG next to it, at full size. The switches are
 * kept per file and come back when it is opened again.
 */
@HiltViewModel
class EditViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val root: VaultRoot,
    private val cache: VaultCache,
) : ViewModel() {

    private val _state = MutableStateFlow(EditState())
    val state: StateFlow<EditState> = _state.asStateFlow()

    private val states = LayerStateStore(context)
    private var doc: LayerDoc? = null
    private var docFile: File? = null
    private var preview: PreviewPixels? = null
    private var visibility = Visibility()
    private val past = ArrayDeque<Visibility>()
    private val future = ArrayDeque<Visibility>()
    private val collapsed = HashSet<Int>()
    private var parents: Map<Int, Int?> = emptyMap()
    /** Outlives the screen: closing a file must finish even after [onCleared]. */
    private val closer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var paintJob: Job? = null
    private var openJob: Job? = null
    private var saveJob: Job? = null
    private var thumbJob: Job? = null

    private val levelStore = LevelStore(context, LevelStore.EDIT)
    private var creatorDepth: Int? = null

    init {
        viewModelScope.launch { root.index.tree.collect { onResume() } }
        viewModelScope.launch {
            levelStore.settings.collect { levels ->
                _state.update { it.copy(levels = levels) }
                publish()
            }
        }
    }

    /** The plain copy of the file open now, in a private work folder; deleted when it is closed. */
    private var workDir: File? = null


    // ---- the list -----------------------------------------------------------------------------

    fun onResume() {
        viewModelScope.launch {
            val layout = root.current()
            creatorDepth = layout.creatorDepth
            val tree = root.index.tree.value
            _state.update {
                it.copy(
                    hasAccess = tree != null,
                    rootPath = layout.root.path,
                    rootName = layout.root.name,
                    presentLevels = Level.present(layout.creatorDepth),
                )
            }
            if (tree == null) {
                _state.update { it.copy(loading = false, items = emptyList()) }
                publish()
                return@launch
            }
            val items = withContext(Dispatchers.Default) { scan(layout, tree) }
            _state.update { it.copy(loading = false, items = items) }
            publish()
        }
    }

    // ---- per-level sort and filter ---------------------------------------------------------

    fun setSort(key: SortKey) = levelStore.update(_state.value.level) { it.pick(key) }
    fun toggleExtension(ext: String) = levelStore.update(_state.value.level) { s ->
        s.copy(extensions = if (ext in s.extensions) s.extensions - ext else s.extensions + ext)
    }
    fun clearFilter() = levelStore.update(_state.value.level) { it.copy(extensions = emptySet(), query = "") }
    fun applyBelow() = levelStore.applyBelow(_state.value.level)
    fun resetLevel() = levelStore.reset(_state.value.level)

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
        publish()
    }

    fun openFolder(entry: LayerFolderEntry) {
        _state.update { it.copy(path = entry.path) }
        publish()
    }

    /** One folder up; false at the top. */
    fun up(): Boolean {
        val path = _state.value.path
        if (path.isEmpty()) return false
        goTo(path.size - 1)
        return true
    }

    /** To the [depth]-th folder of the path (0: the top). */
    fun goTo(depth: Int) {
        _state.update { it.copy(path = it.path.take(depth)) }
        publish()
    }

    /** What the list shows for the folder (or search) now, in this level's order and filter. */
    private fun publish() = _state.update { s ->
        if (s.query.isNotBlank()) {
            val q = s.query
            return@update s.copy(
                folders = emptyList(),
                files = s.items.filter { it.name.contains(q, ignoreCase = true) || it.folder.contains(q, ignoreCase = true) }
                    .sortedWith(compareBy(NaturalOrder) { it.folder + "/" + it.name }),
            )
        }
        /** A folder that is gone (moved, its last file deleted): back to the top. */
        val path = if (s.path.isNotEmpty() && s.items.none { startsWith(it.folders, s.path) }) emptyList() else s.path
        val level = Level.at(path.size, creatorDepth)
        val setting = s.levels[level]
        val inner = s.levels[Level.at(path.size + 1, creatorDepth)]
        val here = s.items.filter { startsWith(it.folders, path) }
        val fileOrder = layeredOrder(setting)
        val files = here.filter { it.folders.size == path.size }
            .filter { setting.extensions.isEmpty() || su.afk.kemonos.vault.files.extensionOf(it.name) in setting.extensions }
            .filter { setting.query.isBlank() || it.name.contains(setting.query.trim(), ignoreCase = true) }
            .sortedWith(fileOrder)
        val folders = layerFoldersAt(here, path, STRIP_LIMIT)
            .filter { setting.query.isBlank() || it.name.contains(setting.query.trim(), ignoreCase = true) }
            .let { list ->
                val byName = Comparator<LayerFolderEntry> { a, b -> NaturalOrder.compare(a.name, b.name) }
                val primary = when (setting.key) {
                    SortKey.ADDED -> compareBy<LayerFolderEntry> { it.modified }.then(byName)
                    SortKey.SIZE -> compareBy<LayerFolderEntry> { it.files }.then(byName)
                    else -> byName
                }
                list.sortedWith(if (setting.ascending) primary else primary.reversed())
            }
            .map { folder -> folder.copy(preview = folder.preview.sortedWith(layeredOrder(inner))) }
        val extensions = here.filter { it.folders.size == path.size }
            .groupingBy { su.afk.kemonos.vault.files.extensionOf(it.name) }.eachCount().toList()
        s.copy(path = path, level = level, folders = folders, files = files, extensions = extensions)
    }

    private fun layeredOrder(setting: su.afk.kemonos.vault.files.LevelSetting): Comparator<LayeredItem> {
        val byName = Comparator<LayeredItem> { a, b -> NaturalOrder.compare(a.name, b.name) }
        val primary = when (setting.key) {
            SortKey.NAME -> byName
            SortKey.ADDED -> compareBy<LayeredItem> { it.modified }.then(byName)
            SortKey.SIZE -> compareBy<LayeredItem> { it.size }.then(byName)
            SortKey.FORMAT -> compareBy<LayeredItem> { su.afk.kemonos.vault.files.extensionOf(it.name) }.then(byName)
        }
        return if (setting.ascending) primary else primary.reversed()
    }

    private fun startsWith(folders: List<String>, path: List<String>): Boolean =
        folders.size >= path.size && folders.subList(0, path.size) == path

    private fun scan(layout: RootLayout, tree: su.afk.kemonos.vault.store.VaultTree): List<LayeredItem> =
        tree.allFiles()
            .filter { LayerFiles.isLayeredName(it.name) }
            .mapNotNull { node ->
                val segments = tree.pathOf(node.id) ?: return@mapNotNull null
                val file = VaultPaths.fileOf(segments)
                LayeredItem(
                    path = file.path,
                    name = node.name,
                    creator = layout.creatorOf(file),
                    folders = segments.dropLast(1),
                    size = node.size,
                    modified = node.modified,
                )
            }
            .toList()

    // ---- the editor -----------------------------------------------------------------------------

    /** [shown] is the file's vault path: a plain copy is made for as long as it is open. */
    fun open(shown: File) {
        closeDoc()
        _state.update { it.copy(editor = EditorState(path = shown.path, name = shown.name)) }
        openJob = viewModelScope.launch {
            val started = System.currentTimeMillis()
            val file = if (VaultPaths.isVirtual(shown)) {
                val node = root.nodeOf(shown)
                if (node == null) {
                    editor { copy(loading = false, error = "保管庫にこのファイルが見つかりません") }
                    return@launch
                }
                val work = root.newWorkDir().also { workDir = it }
                runCatching { cache.materialize(node.id, File(work, node.name)) }.getOrElse { error ->
                    /** Another file opened meanwhile: its screen must not get this one's error. */
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    editor { copy(loading = false, error = "Google ドライブから取り出せませんでした: ${error.message ?: error.javaClass.simpleName}") }
                    return@launch
                }
            } else shown
            /**
             * Opened to the end even when left meanwhile, then closed: an open
             * file nobody holds would never close, nor its plain CLIP copy go.
             * The copy goes in the work folder (deleted with it) when there is one.
             */
            val dir = workDir ?: context.cacheDir
            var made: LayerDoc? = null
            val opened = try {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    runCatching { LayerFiles.open(file, dir) }.also { made = it.getOrNull() }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                /** Left while opening: withContext drops its result on the way back, so it is closed here. */
                made?.let { left -> closer.launch { left.close() } }
                throw cancelled
            }
            if (!isActive) {
                opened.getOrNull()?.let { left -> closer.launch { left.close() } }
                return@launch
            }
            val loaded = opened.getOrElse { error ->
                android.util.Log.w(TAG, "could not open ${file.name}", error)
                editor { copy(loading = false, error = "開けませんでした: ${error.message ?: error.javaClass.simpleName}") }
                return@launch
            }
            doc = loaded
            docFile = file
            docShown = shown
            preview = PreviewPixels(loaded, scaleFor(loaded))
            parents = parentsOf(loaded)
            past.clear()
            future.clear()
            collapsed.clear()
            /** As the person left it last time (kept by vault path, size and time). */
            val saved = withContext(Dispatchers.IO) { states.read(shown, file) }
            val ids = loaded.allNodes().associateBy { it.id }
            visibility = Visibility(saved?.toggles.orEmpty().filterKeys { it in ids })
            saved?.collapsed?.filterTo(collapsed) { it in ids }
            android.util.Log.i(
                TAG,
                "opened ${loaded.format} ${loaded.width}x${loaded.height}: ${loaded.allNodes().size} layers, " +
                    "preview 1/${preview?.scale} in ${System.currentTimeMillis() - started} ms",
            )
            editor {
                copy(
                    loading = false,
                    limitation = loaded.limitation,
                    width = loaded.width,
                    height = loaded.height,
                    message = if (visibility.changed) "前回の表示(切り替えたレイヤー ${visibility.toggles.size} 件)を戻しました" else null,
                )
            }
            refreshRows()
            repaint(thenThumbs = true)
        }
    }

    fun close() {
        closeDoc()
        _state.update { it.copy(editor = null) }
    }

    private fun closeDoc() {
        val jobs = listOfNotNull(openJob, paintJob, saveJob, thumbJob)
        jobs.forEach { it.cancel() }
        val oldDoc = doc
        val oldWork = workDir
        doc = null
        docFile = null
        docShown = null
        preview = null
        workDir = null
        /**
         * Closed only once its jobs have stopped: a paint still reading a
         * closed file would fail and write its error (or the old picture)
         * into the next file's screen. Off the main thread, as the file and
         * its work folder can be big.
         */
        closer.launch {
            jobs.forEach { it.join() }
            oldDoc?.close()
            oldWork?.deleteRecursively()
        }
    }

    private var docShown: File? = null

    override fun onCleared() {
        closeDoc()
    }

    private fun node(id: Int): LayerNode? = doc?.allNodes()?.firstOrNull { it.id == id }

    /** A new set of switches: kept for undo, written down for the file, painted. */
    private fun apply(next: Visibility, message: String? = null) {
        if (next.toggles == visibility.toggles) return
        past.addLast(visibility)
        while (past.size > HISTORY) past.removeFirst()
        future.clear()
        visibility = next
        afterChange(message)
    }

    private fun afterChange(message: String? = null) {
        persist()
        refreshRows()
        editor { copy(message = message) }
        repaint()
    }

    fun toggle(id: Int) {
        val n = node(id) ?: return
        apply(visibility.with(n, !visibility.isOn(n)))
    }

    /** Only this layer (and the folders it is in): to see what it is. Undo brings the rest back. */
    fun solo(id: Int) {
        val current = doc ?: return
        val target = node(id) ?: return
        val ancestors = generateSequence(parents[target.id]) { parents[it] }.toSet()
        val inside = (target as? LayerNode.Group)?.let { group -> descendantsOf(group).mapTo(HashSet()) { it.id } }.orEmpty()
        var next = visibility
        current.allNodes().forEach { n ->
            val on = when {
                n.id == target.id || n.id in ancestors -> true
                n.id in inside -> visibility.isOn(n)
                else -> false
            }
            next = next.with(n, on)
        }
        apply(next, "「${target.name}」だけを表示しています(元に戻すで戻ります)")
    }

    /** Every layer in [id] (a folder) on, or off. */
    fun setAllIn(id: Int, on: Boolean) {
        val group = node(id) as? LayerNode.Group ?: return
        var next = visibility.with(group, true)
        descendantsOf(group).forEach { next = next.with(it, on) }
        apply(next)
    }

    /** Every layer and folder on. */
    fun showAll() {
        val current = doc ?: return
        var next = visibility
        current.allNodes().forEach { next = next.with(it, true) }
        apply(next, "すべてのレイヤーを表示しています")
    }

    /** Back to the layers as the file has them. */
    fun reset() = apply(Visibility(), "保存されたときの表示に戻しました")

    fun undo() {
        val previous = past.removeLastOrNull() ?: return
        future.addLast(visibility)
        visibility = previous
        afterChange()
    }

    fun redo() {
        val next = future.removeLastOrNull() ?: return
        past.addLast(visibility)
        visibility = next
        afterChange()
    }

    fun toggleExpanded(id: Int) {
        if (!collapsed.add(id)) collapsed.remove(id)
        persist()
        refreshRows()
    }

    private fun persist() {
        val file = docFile ?: return
        val shown = docShown ?: return
        val saved = LayerStateStore.Saved(visibility.toggles, collapsed.toSet())
        viewModelScope.launch(Dispatchers.IO) { states.write(shown, file, saved) }
    }

    private fun descendantsOf(group: LayerNode.Group): List<LayerNode> = buildList {
        fun walk(nodes: List<LayerNode>): Unit = nodes.forEach { n ->
            add(n)
            if (n is LayerNode.Group) walk(n.children)
        }
        walk(group.children)
    }

    private fun parentsOf(doc: LayerDoc): Map<Int, Int?> = buildMap {
        fun walk(nodes: List<LayerNode>, parent: Int?): Unit = nodes.forEach { n ->
            put(n.id, parent)
            if (n is LayerNode.Group) walk(n.children, n.id)
        }
        walk(doc.layers, null)
    }

    fun save() {
        val current = doc ?: return
        val source = File(_state.value.editor?.path ?: return)
        if (saveJob?.isActive == true) return
        val chosen = visibility
        saveJob = viewModelScope.launch {
            editor { copy(saving = 0f, message = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    /**
                     * Written privately first, then handed to the outbox at the
                     * source's place in the vault: encrypted and uploaded beside it.
                     */
                    val segments = root.segmentsOf(source) ?: error("保管庫の外のファイルです")
                    val taken = root.index.tree.value?.let { t -> t.folderAt(segments.dropLast(1))?.let { id -> t.childrenOf(id).map { it.name }.toSet() } }.orEmpty()
                    val name = freeName(source.nameWithoutExtension, taken)
                    val work = root.newWorkDir()
                    try {
                        val partial = File(work, "$name.part")
                        val done = partial.outputStream().buffered().use { out ->
                            LayerExport.writePng(current, chosen, out, progress = { p -> editor { copy(saving = p) } }, cancelled = { !isActive })
                        }
                        if (!done) error("保存を中止しました")
                        root.outbox.put(partial, segments.dropLast(1) + name) ?: error("保存できませんでした")
                    } finally {
                        work.deleteRecursively()
                    }
                    File(name)
                }
            }
            editor {
                copy(
                    saving = null,
                    message = result.fold(
                        onSuccess = { "保存しました: ${it.name}（暗号化して Google ドライブへ送ります）" },
                        onFailure = { "保存できませんでした: ${it.message ?: it.javaClass.simpleName}" },
                    ),
                )
            }
        }
    }

    /** "<name>_layers.png", or "<name>_layers (2).png" … when taken. */
    private fun freeName(base: String, taken: Set<String>): String {
        val stem = base + "_layers"
        var candidate = "$stem.png"
        var n = 2
        while (candidate in taken) candidate = "$stem ($n).png".also { n++ }
        return candidate
    }

    private fun editor(change: EditorState.() -> EditorState) = _state.update { s -> s.copy(editor = s.editor?.change()) }

    private fun refreshRows() {
        val current = doc ?: return
        val layers = current.allNodes().filter { it !is LayerNode.Group }
        val shown = shownIds(current)
        editor {
            copy(
                rows = rows(current),
                changed = visibility.changed,
                canUndo = past.isNotEmpty(),
                canRedo = future.isNotEmpty(),
                shownLayers = layers.count { it.id in shown },
                totalLayers = layers.size,
            )
        }
    }

    /** Ids of the nodes in the picture: on, inside folders that are on. */
    private fun shownIds(doc: LayerDoc): Set<Int> = buildSet {
        fun walk(nodes: List<LayerNode>): Unit = nodes.forEach { n ->
            if (!visibility.isOn(n)) return@forEach
            add(n.id)
            if (n is LayerNode.Group) walk(n.children)
        }
        walk(doc.layers)
    }

    private fun repaint(thenThumbs: Boolean = false) {
        val current = doc ?: return
        val pixels = preview ?: return
        val chosen = visibility
        paintJob?.cancel()
        paintJob = viewModelScope.launch(Dispatchers.Default) {
            editor { copy(painting = true) }
            val started = System.currentTimeMillis()
            val bitmap = runCatching {
                if (current.limitation != null) {
                    current.merged?.let { merged -> paintMerged(current, merged, pixels.scale) }
                } else {
                    /** The layers to be shown are read first, four at a time. */
                    val needed = visiblePixelLayers(current.layers, chosen).filterNot(pixels::isLoaded)
                    val gate = Semaphore(PARALLEL_READS)
                    needed.map { node -> async { gate.withPermit { ensureActive(); pixels.load(node) } } }.awaitAll()
                    ensureActive()
                    val surface = Surface(Box(0, 0, pixels.width, pixels.height))
                    Compositor(pixels, chosen).paint(current.layers, surface)
                    LayerBitmaps.toBitmap(surface)
                }
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            /** Stopped, or another file opened meanwhile: this result is not for the screen. */
            ensureActive()
            if (doc !== current) return@launch
            val image = bitmap.getOrNull()
            android.util.Log.i(TAG, "painted in ${System.currentTimeMillis() - started} ms" + (bitmap.exceptionOrNull()?.let { " failed: $it" } ?: ""))
            editor {
                copy(
                    painting = false,
                    preview = image?.asImageBitmap() ?: preview,
                    error = bitmap.exceptionOrNull()?.let { "表示できませんでした: ${it.message ?: it.javaClass.simpleName}" } ?: error,
                )
            }
            if (thenThumbs) startThumbs()
        }
    }

    /**
     * Small pictures of every layer for the list. Hidden layers are read
     * too, behind the picture: their marks say what they are before they are
     * turned on.
     */
    private fun startThumbs() {
        val current = doc ?: return
        val pixels = preview ?: return
        if (current.limitation != null) return
        thumbJob?.cancel()
        thumbJob = viewModelScope.launch(Dispatchers.Default) {
            val layers = current.allNodes().filterIsInstance<LayerNode.Pixels>()
            val done = HashMap(_state.value.editor?.thumbs.orEmpty())
            val gate = Semaphore(2)
            var last = 0L
            layers.chunked(8).forEach { chunk ->
                chunk.map { node -> async { gate.withPermit { ensureActive(); pixels.load(node) } } }.awaitAll()
                chunk.forEach { node ->
                    if (node.id in done) return@forEach
                    pixels.surfaceOf(node)?.let { LayerBitmaps.thumbnail(it, THUMB_PX) }?.let { done[node.id] = it.asImageBitmap() }
                }
                val now = System.currentTimeMillis()
                if (now - last > 300) {
                    last = now
                    val snapshot = HashMap(done)
                    ensureActive()
                    if (doc !== current) return@launch
                    editor { copy(thumbs = snapshot) }
                }
            }
            ensureActive()
            if (doc !== current) return@launch
            editor { copy(thumbs = HashMap(done)) }
        }
    }

    private fun paintMerged(doc: LayerDoc, merged: LayerPixels, scale: Int): Bitmap {
        val single = LayerDoc(doc.width, doc.height, listOf(LayerNode.Pixels(-1, "merged", true, 255, Blend.NORMAL, false, pixels = merged)), doc.format, null)
        val pixels = PreviewPixels(single, scale)
        val surface = Surface(Box(0, 0, pixels.width, pixels.height))
        Compositor(pixels, Visibility()).paint(single.layers, surface)
        return LayerBitmaps.toBitmap(surface)
    }

    private fun visiblePixelLayers(nodes: List<LayerNode>, chosen: Visibility): List<LayerNode.Pixels> = buildList {
        fun walk(list: List<LayerNode>) {
            list.forEach { node ->
                if (!chosen.isOn(node)) return@forEach
                when (node) {
                    is LayerNode.Pixels -> add(node)
                    is LayerNode.Group -> walk(node.children)
                    is LayerNode.Other -> Unit
                }
            }
        }
        walk(nodes)
    }

    private fun rows(doc: LayerDoc): List<LayerRow> = buildList {
        fun walk(nodes: List<LayerNode>, depth: Int, parentShown: Boolean) {
            /** The program's layer list starts at the top. */
            nodes.asReversed().forEach { node ->
                val on = visibility.isOn(node)
                val shown = parentShown && on
                val group = node as? LayerNode.Group
                val expanded = group != null && node.id !in collapsed
                add(
                    LayerRow(
                        id = node.id,
                        name = node.name.ifBlank { "(名前なし)" },
                        depth = depth,
                        isGroup = group != null,
                        expanded = expanded,
                        on = on,
                        shown = shown,
                        note = noteOf(node),
                        drawable = node !is LayerNode.Other,
                    ),
                )
                if (group != null && expanded) walk(group.children, depth + 1, shown)
            }
        }
        walk(doc.layers, 0, true)
    }

    private fun noteOf(node: LayerNode): String = buildList {
        if (node.clipped) add("クリッピング")
        if (node.blend != Blend.NORMAL && node.blend != Blend.PASS_THROUGH) add(node.blend.label)
        if (node.opacity < 255) add("${(node.opacity * 100 + 127) / 255}%")
        if (node is LayerNode.Group) add("${descendantsOf(node).count { it !is LayerNode.Group }} 枚")
        if (node is LayerNode.Other) add("${node.kind}(表示には反映されません)")
    }.joinToString(" · ")

    /**
     * Shrinks the picture for the screen: at most 2048 pixels on its long
     * side, and small enough that all its layers fit in memory at once (a
     * file with a hundred full-size layers gets a smaller preview).
     */
    private fun scaleFor(doc: LayerDoc): Int {
        var scale = maxOf(1, PreviewPixels.ceilDiv(maxOf(doc.width, doc.height), MAX_SIDE))
        val area = doc.allNodes().sumOf { node ->
            ((node as? LayerNode.Pixels)?.pixels?.bounds?.let { it.width.toLong() * it.height } ?: 0L)
        }
        val budget = minOf(Runtime.getRuntime().maxMemory() / 3, MAX_BUDGET)
        while (area / (scale.toLong() * scale) * 4 > budget && scale < 64) scale++
        return scale
    }

    private companion object {
        const val TAG = "LayerEditor"
        const val MAX_SIDE = 2048
        const val MAX_BUDGET = 384L * 1024 * 1024
        const val PARALLEL_READS = 4
        const val HISTORY = 100
        const val THUMB_PX = 96
        /** Files under a folder's row, as many as Browse's strip. */
        const val STRIP_LIMIT = 20
    }
}
