package su.afk.kemonos.vault.wallpaper

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.files.VaultRoot
import su.afk.kemonos.vault.files.VaultPaths
import su.afk.kemonos.vault.files.VaultDirectory
import su.afk.kemonos.vault.files.NaturalOrder
import java.io.File
import java.util.UUID
import javax.inject.Inject

enum class WpTab(val label: String) { ALBUMS("アルバム"), FOLDERS("フォルダ"), SCHEDULE("スケジュール"), SETTINGS("設定") }

/** Screens opened on top of the tabs. */
sealed interface WpPage {
    data class Album(val id: String) : WpPage
    data class Folder(val path: String) : WpPage
    data class Crop(val ref: ImageRef) : WpPage
    data class EditSchedule(val schedule: WpSchedule, val isNew: Boolean) : WpPage
    data class PickPictures(val albumId: String) : WpPage
    data object ChooseFolder : WpPage

    /** Creator folders of the save folder, one or several. */
    data object ChooseCreators : WpPage

    /** The files of [creators] one creator at a time ([index]), their post folders taken away. */
    data class CreatorFiles(val creators: List<String>, val index: Int) : WpPage
}

/** A creator folder in the picker: its name, where it is, how many wallpaper files it holds in all. */
data class CreatorChoice(val name: String, val path: String, val files: Int)

/** One creator's files as one flat folder, for choosing. */
data class VirtualFolder(
    val path: String,
    val files: List<ImageRef> = emptyList(),
    val selected: Set<ImageRef> = emptySet(),
    val loading: Boolean = true,
)

/** A folder being browsed in one of the pickers. */
data class PickerFolder(
    val dir: String,
    val subfolders: List<String> = emptyList(),
    val pictures: List<ImageRef> = emptyList(),
    val selected: Set<ImageRef> = emptyList<ImageRef>().toSet(),
    val loading: Boolean = true,
    /** Every picture here before the level's filter, for its format chips. */
    val allPictures: List<ImageRef> = emptyList(),
)

data class CropState(
    val ref: ImageRef,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val mode: WpSize = WpSize.FIXED,
    /** Crop per mode as edited; saved only with the check button. */
    val crops: Map<WpSize, CropRect> = emptyMap(),
    /** The picture could not be read (gone, or not a picture after all): nothing to crop. */
    val unreadable: Boolean = false,
)

data class WpUi(
    val tab: WpTab = WpTab.ALBUMS,
    /** The level the picker (or a creator's files) shows: its sort and filter are the ones the bar changes. */
    val pickerLevel: su.afk.kemonos.vault.files.Level = su.afk.kemonos.vault.files.Level.CREATOR,
    val pages: List<WpPage> = emptyList(),
    /** Pictures of the album or folder page on top. */
    val pictures: List<ImageRef> = emptyList(),
    /** Album/folder -> (cover, count) for the lists. */
    val covers: Map<WpSource, Pair<ImageRef?, Int>> = emptyMap(),
    val ourWallpaperActive: Boolean = false,
    val exactAlarms: Boolean = true,
    val picker: PickerFolder? = null,
    val creators: List<CreatorChoice>? = null,
    val chosenCreators: Set<String> = emptySet(),
    val virtual: VirtualFolder? = null,
    val crop: CropState? = null,
    /** Set when the system's live wallpaper screen should open; cleared once opened. */
    val openChooser: Boolean = false,
    val screenWidth: Int = 1080,
    val screenHeight: Int = 2400,
)

@HiltViewModel
class WallpaperViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    val controller: WallpaperController,
    private val root: VaultRoot,
) : ViewModel() {

    val data: StateFlow<WpData> = controller.store.data

    private val _ui = MutableStateFlow(WpUi())
    val ui: StateFlow<WpUi> = _ui.asStateFlow()

    private val store get() = controller.store

    init {
        val metrics = context.resources.displayMetrics
        _ui.update { it.copy(screenWidth = minOf(metrics.widthPixels, metrics.heightPixels), screenHeight = maxOf(metrics.widthPixels, metrics.heightPixels)) }
        /** Covers only depend on albums and folders: not redone on every wallpaper change. */
        viewModelScope.launch {
            store.data.map { it.albums to it.folders }.distinctUntilChanged().collect { loadCovers() }
        }
        viewModelScope.launch { root.layout.collect { saveFolder = it.root.path } }
    }

    /** On resume: the person may have set (or replaced) the wallpaper, or allowed exact alarms. */
    fun refreshStatus() {
        _ui.update { it.copy(ourWallpaperActive = controller.isOurWallpaperActive(), exactAlarms = controller.canScheduleExact()) }
        controller.rescheduleAlarms()
        _ui.value.pages.lastOrNull()?.let(::loadPage)
    }

    fun setTab(tab: WpTab) = _ui.update { it.copy(tab = tab) }

    fun open(page: WpPage) {
        _ui.update { it.copy(pages = it.pages + page) }
        loadPage(page)
    }

    /** false when there is nothing to close: back then leaves the menu. */
    fun back(): Boolean {
        val closing = _ui.value.pages.lastOrNull() ?: return false
        _ui.update {
            it.copy(
                pages = it.pages.dropLast(1),
                picker = if (closing is WpPage.PickPictures || closing == WpPage.ChooseFolder) null else it.picker,
                creators = if (closing == WpPage.ChooseCreators) null else it.creators,
                chosenCreators = if (closing == WpPage.ChooseCreators) emptySet() else it.chosenCreators,
                virtual = if (closing is WpPage.CreatorFiles) null else it.virtual,
                crop = if (closing is WpPage.Crop) null else it.crop,
            )
        }
        _ui.value.pages.lastOrNull()?.let(::loadPage)
        return true
    }

    private fun loadPage(page: WpPage) {
        when (page) {
            is WpPage.Album -> loadPictures(WpSource.Album(page.id))
            is WpPage.Folder -> loadPictures(WpSource.Folder(page.path))
            is WpPage.Crop -> loadCrop(page.ref)
            is WpPage.PickPictures -> if (_ui.value.picker == null) browsePicker(startDir())
            WpPage.ChooseFolder -> if (_ui.value.picker == null) browsePicker(startDir())
            WpPage.ChooseCreators -> if (_ui.value.creators == null) loadCreators()
            is WpPage.CreatorFiles -> loadVirtual(page.creators[page.index])
            is WpPage.EditSchedule -> Unit
        }
    }

    private fun loadPictures(source: WpSource) {
        viewModelScope.launch {
            val pictures = withContext(Dispatchers.IO) { WallpaperStore.picturesOf(store.data.value, source) }
            _ui.update { it.copy(pictures = pictures) }
        }
    }

    private fun loadCovers() {
        viewModelScope.launch {
            val data = store.data.value
            val covers = withContext(Dispatchers.IO) {
                WallpaperStore.allSources(data).associateWith { source ->
                    val pictures = WallpaperStore.picturesOf(data, source)
                    pictures.firstOrNull() to pictures.size
                }
            }
            _ui.update { it.copy(covers = covers) }
            _ui.value.pages.lastOrNull()?.let { page ->
                if (page is WpPage.Album) loadPictures(WpSource.Album(page.id))
            }
        }
    }

    // ---- starting ------------------------------------------------------------------------

    /**
     * Shows [source] (from [startAt] when given). When this app's wallpaper is
     * not the one in use, the system screen to set it opens: Android lets only
     * the person confirm a live wallpaper.
     */
    fun start(source: WpSource, startAt: ImageRef? = null) {
        viewModelScope.launch(Dispatchers.IO) { controller.switchTo(source, startAt) }
        if (!controller.isOurWallpaperActive()) _ui.update { it.copy(openChooser = true) }
    }

    fun setAsWallpaper() = _ui.update { it.copy(openChooser = true) }

    fun chooserOpened() = _ui.update { it.copy(openChooser = false) }

    fun chooserIntent(): Intent = controller.chooserIntent()

    // ---- albums and folders ---------------------------------------------------------------

    fun createAlbum(name: String) {
        val id = store.createAlbum(name)
        open(WpPage.Album(id))
    }

    fun renameAlbum(id: String, name: String) = store.renameAlbum(id, name)

    fun deleteAlbum(id: String) = store.deleteAlbum(id)

    fun removeFromAlbum(id: String, ref: ImageRef) {
        store.removeFromAlbum(id, ref)
        _ui.update { it.copy(pictures = it.pictures - ref) }
    }

    /** Pictures chosen in the system file picker; access is kept across restarts. */
    fun addPicked(albumId: String, uris: List<Uri>) {
        val kept = uris.mapNotNull { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                uri.toString()
            }.getOrNull()
        }
        if (kept.isNotEmpty()) store.addToAlbum(albumId, kept)
    }

    fun removeFolder(path: String) = store.removeFolder(path)

    // ---- pickers -------------------------------------------------------------------------

    /** The save folder (Pawchiv): pickers start there. */
    @Volatile private var saveFolder: String = android.os.Environment.getExternalStorageDirectory().absolutePath

    /** Pickers start at the vault's top. */
    private fun startDir(): String = VaultPaths.ROOT.path

    /**
     * One folder of the picker, sorted and filtered by the 壁紙 menu's
     * settings for its level ([su.afk.kemonos.vault.files.Level]).
     */
    fun browsePicker(dir: String) {
        val keep = _ui.value.picker?.selected.orEmpty()
        _ui.update { it.copy(picker = PickerFolder(dir = dir, selected = keep)) }
        viewModelScope.launch {
            val listed = withContext(Dispatchers.IO) {
                if (VaultPaths.isVirtual(dir)) {
                    val (folders, _) = VaultDirectory.list(dir) ?: (emptyList<String>() to emptyList())
                    folders to WallpaperStore.picturesIn(dir)
                } else {
                    val files = File(dir).listFiles().orEmpty().filter { !it.name.startsWith(".") }
                    val folders = files.filter { it.isDirectory }.map { it.absolutePath }
                    folders to WallpaperStore.picturesIn(dir)
                }
            }
            val depth = VaultPaths.segments(dir)?.size ?: 0
            val level = su.afk.kemonos.vault.files.Level.at(depth, root.current().creatorDepth)
            _ui.update {
                it.copy(
                    pickerLevel = level,
                    picker = it.picker?.copy(
                        subfolders = arrangeFolders(listed.first, level),
                        pictures = arrangeFiles(listed.second, level),
                        allPictures = listed.second,
                        loading = false,
                    ),
                )
            }
        }
    }

    fun pickerUp() {
        val dir = _ui.value.picker?.dir ?: return
        if (VaultPaths.isVirtual(dir)) {
            val segments = VaultPaths.segments(dir) ?: return
            if (segments.isEmpty()) return
            browsePicker(VaultPaths.pathOf(segments.dropLast(1)))
            return
        }
        val file = File(dir)
        val storage = android.os.Environment.getExternalStorageDirectory().absolutePath
        if (file.absolutePath == storage) return
        file.parentFile?.let { browsePicker(it.absolutePath) }
    }

    // ---- per-level sort and filter (picker and creator files) ------------------------------

    val levels = su.afk.kemonos.vault.files.LevelStore(context, su.afk.kemonos.vault.files.LevelStore.WALLPAPER)

    private fun entriesOf(refs: List<String>, folders: Boolean): List<su.afk.kemonos.vault.files.Entry> = refs.map { ref ->
        val node = if (VaultPaths.isVirtual(ref)) root.nodeOf(ref) else null
        val tree = root.index.tree.value
        val stats = if (folders && node != null && tree != null) tree.statsOf(node.id) else null
        su.afk.kemonos.vault.files.Entry(
            path = ref,
            name = ref.substringAfterLast('/'),
            isDirectory = folders,
            size = stats?.bytes ?: node?.size ?: File(ref).length(),
            modified = stats?.newest ?: node?.modified ?: File(ref).lastModified(),
        )
    }

    private fun arrangeFolders(refs: List<String>, level: su.afk.kemonos.vault.files.Level): List<String> {
        val setting = levels[level]
        return su.afk.kemonos.vault.files.Listing.arrange(entriesOf(refs, folders = true), setting.order, su.afk.kemonos.vault.files.ListFilter(query = setting.query))
            .map { it.path }
    }

    private fun arrangeFiles(refs: List<String>, level: su.afk.kemonos.vault.files.Level): List<String> {
        val setting = levels[level]
        return su.afk.kemonos.vault.files.Listing.arrange(entriesOf(refs, folders = false), setting.order, setting.filter)
            .map { it.path }
    }

    private fun relist() {
        _ui.value.picker?.dir?.let(::browsePicker)
        _ui.value.virtual?.path?.let { path ->
            _ui.update { it.copy(virtual = null) }
            loadVirtual(path)
        }
    }

    private val editLevel: su.afk.kemonos.vault.files.Level get() = _ui.value.pickerLevel

    fun setSort(key: su.afk.kemonos.vault.files.SortKey) { levels.update(editLevel) { it.pick(key) }; relist() }
    fun toggleExtension(ext: String) {
        levels.update(editLevel) { s -> s.copy(extensions = if (ext in s.extensions) s.extensions - ext else s.extensions + ext) }
        relist()
    }
    fun clearFilter() { levels.update(editLevel) { it.copy(extensions = emptySet(), query = "") }; relist() }
    fun applyBelow() { levels.applyBelow(editLevel); relist() }
    fun resetLevel() { levels.reset(editLevel); relist() }

    fun togglePicked(ref: ImageRef) = _ui.update { s ->
        val picker = s.picker ?: return@update s
        val selected = if (ref in picker.selected) picker.selected - ref else picker.selected + ref
        s.copy(picker = picker.copy(selected = selected))
    }

    fun pickAllHere() = _ui.update { s ->
        val picker = s.picker ?: return@update s
        s.copy(picker = picker.copy(selected = picker.selected + picker.pictures))
    }

    fun confirmPicked(albumId: String) {
        val chosen = _ui.value.picker?.selected.orEmpty()
        /** Kept in name order, folder by folder: the order they were browsed is not meaningful. */
        store.addToAlbum(albumId, chosen.sortedWith { a, b -> NaturalOrder.compare(a, b) })
        back()
    }

    // ---- creator folders --------------------------------------------------------------

    /** The creator folders under the save folder, at the depth its layout puts them. */
    private fun loadCreators() {
        viewModelScope.launch {
            val layout = root.current()
            val found = withContext(Dispatchers.IO) {
                val depth = layout.creatorDepth ?: 0
                var level = VaultDirectory.list(VaultPaths.ROOT.path)?.first.orEmpty()
                repeat(depth) {
                    level = level.flatMap { dir -> VaultDirectory.list(dir)?.first.orEmpty() }
                }
                /** Creators in the order and filter of the 作者 level. */
                arrangeFolders(level, su.afk.kemonos.vault.files.Level.CREATOR)
                    .map { dir -> CreatorChoice(dir.substringAfterLast('/'), dir, WallpaperStore.picturesUnder(dir).size) }
                    .filter { it.files > 0 }
            }
            _ui.update { it.copy(creators = found, pickerLevel = su.afk.kemonos.vault.files.Level.CREATOR) }
        }
    }

    fun toggleCreator(path: String) = _ui.update { s ->
        s.copy(chosenCreators = if (path in s.chosenCreators) s.chosenCreators - path else s.chosenCreators + path)
    }

    /** On to the chosen creators' files, one creator after another, in the list's order. */
    fun confirmCreators() {
        val order = _ui.value.creators.orEmpty().map { it.path }
        val chosen = order.filter { it in _ui.value.chosenCreators }
        if (chosen.isEmpty()) return
        open(WpPage.CreatorFiles(chosen, 0))
    }

    private fun loadVirtual(path: String) {
        if (_ui.value.virtual?.path == path) return
        _ui.update { it.copy(virtual = VirtualFolder(path)) }
        viewModelScope.launch {
            /** Every file below the creator, in the order and filter of the ファイル level. */
            val files = withContext(Dispatchers.IO) { arrangeFiles(WallpaperStore.picturesUnder(path), su.afk.kemonos.vault.files.Level.FILES) }
            _ui.update { it.copy(pickerLevel = su.afk.kemonos.vault.files.Level.FILES) }
            _ui.update { s -> if (s.virtual?.path == path) s.copy(virtual = s.virtual.copy(files = files, loading = false)) else s }
        }
    }

    fun toggleVirtual(ref: ImageRef) = _ui.update { s ->
        val v = s.virtual ?: return@update s
        s.copy(virtual = v.copy(selected = if (ref in v.selected) v.selected - ref else v.selected + ref))
    }

    fun selectAllVirtual(all: Boolean) = _ui.update { s ->
        val v = s.virtual ?: return@update s
        s.copy(virtual = v.copy(selected = if (all) v.files.toSet() else emptySet()))
    }

    /**
     * This creator done: the chosen files go into an album named after the
     * creator ([wholeFolder]: the creator's folder itself, subfolders and
     * all, so later downloads join in). Then the next chosen creator.
     */
    fun finishCreator(page: WpPage.CreatorFiles, wholeFolder: Boolean) {
        val v = _ui.value.virtual ?: return
        val name = File(v.path).name
        when {
            wholeFolder -> store.addFolder(v.path, recursive = true)
            v.selected.isNotEmpty() -> {
                val album = store.albumNamed(name)
                /** In the folder's own order, not the order they were tapped. */
                store.addToAlbum(album, v.files.filter { it in v.selected })
            }
        }
        val next = page.index + 1
        _ui.update { it.copy(pages = it.pages.dropLast(1), virtual = null) }
        if (next < page.creators.size) {
            open(page.copy(index = next))
        } else {
            /** All done: out of the creator picker as well, to where it started. */
            _ui.update { s ->
                s.copy(
                    pages = s.pages.filterNot { it == WpPage.ChooseCreators },
                    creators = null,
                    chosenCreators = emptySet(),
                    tab = if (wholeFolder) WpTab.FOLDERS else WpTab.ALBUMS,
                )
            }
        }
    }

    fun confirmFolder() {
        val dir = _ui.value.picker?.dir ?: return
        store.addFolder(dir)
        back()
    }

    // ---- crops ---------------------------------------------------------------------------

    private fun loadCrop(ref: ImageRef) {
        if (_ui.value.crop?.ref == ref) return
        _ui.update { it.copy(crop = CropState(ref = ref, mode = store.data.value.settings.size)) }
        viewModelScope.launch {
            val (w, h) = withContext(Dispatchers.IO) { WallpaperBitmaps.size(context, ref) }
            val saved = store.data.value.crops[ref].orEmpty()
            _ui.update { s ->
                val crop = s.crop?.takeIf { it.ref == ref } ?: return@update s
                if (w <= 0 || h <= 0) return@update s.copy(crop = crop.copy(unreadable = true))
                s.copy(crop = crop.copy(imageWidth = w, imageHeight = h, crops = WpSize.entries.associateWith { mode ->
                    saved[mode] ?: CropMath.centred(w, h, aspect(mode))
                }))
            }
        }
    }

    /** Width / height of the wallpaper in [mode]: the screen, or a square as tall as it. */
    fun aspect(mode: WpSize): Float {
        val s = _ui.value
        return if (mode == WpSize.FIXED) s.screenWidth.toFloat() / s.screenHeight else 1f
    }

    fun setCropMode(mode: WpSize) = _ui.update { it.copy(crop = it.crop?.copy(mode = mode)) }

    fun moveCrop(dx: Float, dy: Float, scale: Float) = _ui.update { s ->
        val crop = s.crop ?: return@update s
        val current = crop.crops[crop.mode] ?: return@update s
        val moved = CropMath.moveAndScale(current, dx, dy, scale, crop.imageWidth, crop.imageHeight)
        s.copy(crop = crop.copy(crops = crop.crops + (crop.mode to moved)))
    }

    fun resetCrop() = _ui.update { s ->
        val crop = s.crop?.takeIf { it.imageWidth > 0 && it.imageHeight > 0 } ?: return@update s
        s.copy(crop = crop.copy(crops = crop.crops + (crop.mode to CropMath.centred(crop.imageWidth, crop.imageHeight, aspect(crop.mode)))))
    }

    fun saveCrop() {
        val crop = _ui.value.crop?.takeIf { it.imageWidth > 0 && it.imageHeight > 0 } ?: return
        crop.crops.forEach { (mode, rect) ->
            val centred = CropMath.centred(crop.imageWidth, crop.imageHeight, aspect(mode))
            /** The centred default is what happens without a crop anyway: not stored, so no badge. */
            store.setCrop(crop.ref, mode, rect.takeIf { !it.closeTo(centred) })
        }
        back()
    }

    fun cancelCrop() {
        back()
    }

    // ---- schedules and settings ----------------------------------------------------------

    fun newSchedule() = open(WpPage.EditSchedule(WpSchedule(id = UUID.randomUUID().toString(), hour = 8, minute = 0), isNew = true))

    fun saveSchedule(schedule: WpSchedule) {
        store.upsertSchedule(schedule)
        controller.rescheduleAlarms()
        back()
    }

    fun toggleSchedule(schedule: WpSchedule, active: Boolean) {
        store.upsertSchedule(schedule.copy(active = active))
        controller.rescheduleAlarms()
    }

    fun deleteSchedule(id: String) {
        store.deleteSchedule(id)
        controller.rescheduleAlarms()
        back()
    }

    fun setInterval(interval: WpInterval) = store.update { it.copy(interval = interval) }

    fun updateSettings(transform: (WpSettings) -> WpSettings) = store.update { it.copy(settings = transform(it.settings)) }

    /** Android 12+: the screen where exact alarms are allowed for this app. */
    fun exactAlarmIntent(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
        } else {
            null
        }

    private fun CropRect.closeTo(other: CropRect): Boolean =
        kotlin.math.abs(left - other.left) < 0.002f && kotlin.math.abs(top - other.top) < 0.002f &&
            kotlin.math.abs(right - other.right) < 0.002f && kotlin.math.abs(bottom - other.bottom) < 0.002f
}
