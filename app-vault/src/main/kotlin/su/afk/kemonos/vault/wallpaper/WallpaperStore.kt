package su.afk.kemonos.vault.wallpaper

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import su.afk.kemonos.vault.files.FormatFamily
import su.afk.kemonos.vault.files.NaturalOrder
import su.afk.kemonos.vault.files.extensionOf
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Albums, folders, crops, schedules and settings of the wallpaper menu, kept
 * as one JSON file in the app's private storage. Writes are small and rare
 * (a tap in the menu, one wallpaper change), so they go straight to disk.
 */
@Singleton
class WallpaperStore @Inject constructor(
    @param:ApplicationContext context: Context,
) {
    private val file = File(context.filesDir, "wallpaper.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _data = MutableStateFlow(load())
    val data: StateFlow<WpData> = _data.asStateFlow()

    /**
     * Changes the data at once; the file follows.
     *
     * From the main thread the write is put off a moment and done in the
     * background, so dragging a slider does not rewrite the file on the UI
     * thread dozens of times. From other threads (the wallpaper service, the
     * alarm receiver) it is written right away: such a process may end soon.
     */
    fun update(transform: (WpData) -> WpData) {
        val next = synchronized(this) {
            val changed = transform(_data.value)
            if (changed == _data.value) return
            _data.value = changed
            changed
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) scheduleWrite() else write(next)
    }

    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "wallpaper-store").apply { isDaemon = true } }
    private val writePending = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun scheduleWrite() {
        if (!writePending.compareAndSet(false, true)) return
        writer.execute {
            Thread.sleep(WRITE_DELAY_MS)
            writePending.set(false)
            write(_data.value)
        }
    }

    private val fileLock = Any()

    private fun write(data: WpData) = synchronized(fileLock) {
        runCatching {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(json.encodeToString(data))
            if (!temp.renameTo(file)) {
                file.writeText(temp.readText())
                temp.delete()
            }
        }
    }

    private fun load(): WpData = runCatching {
        if (file.isFile) json.decodeFromString<WpData>(file.readText()) else WpData()
    }.getOrDefault(WpData())

    // ---- albums and folders ---------------------------------------------------------------

    fun createAlbum(name: String): String {
        val id = UUID.randomUUID().toString()
        update { it.copy(albums = it.albums + WpAlbum(id, name.trim().ifBlank { "アルバム ${it.albums.size + 1}" })) }
        return id
    }

    fun renameAlbum(id: String, name: String) = update { d ->
        d.copy(albums = d.albums.map { if (it.id == id) it.copy(name = name.trim().ifBlank { it.name }) else it })
    }

    fun deleteAlbum(id: String) = update { d ->
        d.copy(
            albums = d.albums.filter { it.id != id },
            active = d.active.takeUnless { it == WpSource.Album(id) },
        )
    }

    /** Adds pictures the album does not have yet, keeping their order. */
    fun addToAlbum(id: String, images: List<ImageRef>) = update { d ->
        d.copy(albums = d.albums.map { album ->
            if (album.id == id) album.copy(images = (album.images + images).distinct()) else album
        })
    }

    fun removeFromAlbum(id: String, image: ImageRef) = update { d ->
        d.copy(albums = d.albums.map { if (it.id == id) it.copy(images = it.images - image) else it })
    }

    fun addFolder(path: String, recursive: Boolean = false) = update { d ->
        val existing = d.folders.firstOrNull { it.path == path }
        when {
            existing == null -> d.copy(folders = d.folders + WpFolder(path, recursive))
            /** Adding it again with its subfolders widens it; never the other way. */
            recursive && !existing.recursive -> d.copy(folders = d.folders.map { if (it.path == path) it.copy(recursive = true) else it })
            else -> d
        }
    }

    /** An album with this name, made if there is none: one per creator from the creator picker. */
    fun albumNamed(name: String): String =
        data.value.albums.firstOrNull { it.name == name }?.id ?: createAlbum(name)

    fun removeFolder(path: String) = update { d ->
        d.copy(
            folders = d.folders.filter { it.path != path },
            active = d.active.takeUnless { it == WpSource.Folder(path) },
        )
    }

    fun setCrop(image: ImageRef, size: WpSize, crop: CropRect?) = update { d ->
        val forImage = d.crops[image].orEmpty().let { if (crop == null) it - size else it + (size to crop) }
        d.copy(crops = if (forImage.isEmpty()) d.crops - image else d.crops + (image to forImage))
    }

    fun upsertSchedule(schedule: WpSchedule) = update { d ->
        val exists = d.schedules.any { it.id == schedule.id }
        d.copy(schedules = if (exists) d.schedules.map { if (it.id == schedule.id) schedule else it } else d.schedules + schedule)
    }

    fun deleteSchedule(id: String) = update { d -> d.copy(schedules = d.schedules.filter { it.id != id }) }

    companion object {
        private const val WRITE_DELAY_MS = 300L

        /** What the wallpaper can show: pictures, GIFs and videos. */
        fun isPicture(name: String): Boolean = kindOf(name) != null

        /**
         * How a file is shown, by its extension (for a content:// address, by
         * the type the picker gave, as "name.ext" is not known). null: not a
         * wallpaper file.
         */
        fun kindOf(nameOrRef: String, mimeType: String? = null): WpMediaKind? {
            if (mimeType != null) return when {
                mimeType == "image/gif" -> WpMediaKind.ANIMATED
                mimeType.startsWith("video/") -> WpMediaKind.VIDEO
                mimeType.startsWith("image/") -> WpMediaKind.STILL
                else -> null
            }
            return when (FormatFamily.of(extensionOf(nameOrRef.substringAfterLast('/')))) {
                FormatFamily.IMAGE -> WpMediaKind.STILL
                FormatFamily.GIF -> WpMediaKind.ANIMATED
                FormatFamily.VIDEO -> WpMediaKind.VIDEO
                else -> null
            }
        }

        /** The files directly in [path], in name order. Reads the disk. */
        fun picturesIn(path: String): List<ImageRef> {
            if (su.afk.kemonos.vault.files.VaultPaths.isVirtual(path)) {
                return su.afk.kemonos.vault.files.VaultDirectory.list(path)?.second.orEmpty()
                    .filter { isPicture(it.substringAfterLast('/')) }
                    .sortedWith { a, b -> NaturalOrder.compare(a.substringAfterLast('/'), b.substringAfterLast('/')) }
            }
            return File(path).listFiles().orEmpty()
                .filter { it.isFile && !it.name.startsWith(".") && isPicture(it.name) }
                .sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
                .map { it.absolutePath }
        }

        /**
         * Every file under [path], subfolders included, as one list: a
         * "virtual folder" with the folders taken away. In order of their path
         * below [path], so a creator's posts stay in order and together.
         */
        fun picturesUnder(path: String): List<ImageRef> {
            if (su.afk.kemonos.vault.files.VaultPaths.isVirtual(path)) {
                return su.afk.kemonos.vault.files.VaultDirectory.filesUnder(path)
                    .filter { isPicture(it.substringAfterLast('/')) }
                    .sortedWith { a, b -> NaturalOrder.compare(a.removePrefix(path), b.removePrefix(path)) }
            }
            val base = File(path).absoluteFile
            return base.walkTopDown()
                .onEnter { it == base || !it.name.startsWith(".") }
                .filter { it.isFile && !it.name.startsWith(".") && isPicture(it.name) }
                .map { it.absolutePath }
                .sortedWith { a, b -> NaturalOrder.compare(a.removePrefix(base.path), b.removePrefix(base.path)) }
                .toList()
        }

        /** The pictures of [source] as they are now. Reads the disk for folders. */
        fun picturesOf(data: WpData, source: WpSource?): List<ImageRef> = when (source) {
            is WpSource.Album -> data.albums.firstOrNull { it.id == source.id }?.images.orEmpty()
                .filter { ref ->
                    ref.startsWith("content://") ||
                        (if (su.afk.kemonos.vault.files.VaultPaths.isVirtual(ref)) su.afk.kemonos.vault.files.VaultDirectory.exists(ref) else File(ref).isFile)
                }
            is WpSource.Folder ->
                if (data.folders.firstOrNull { it.path == source.path }?.recursive == true) picturesUnder(source.path)
                else picturesIn(source.path)
            null -> emptyList()
        }

        /** Albums first, then folders, as listed in the menu. */
        fun allSources(data: WpData): List<WpSource> =
            data.albums.map { WpSource.Album(it.id) } + data.folders.map { WpSource.Folder(it.path) }

        fun nameOf(data: WpData, source: WpSource?): String = when (source) {
            is WpSource.Album -> data.albums.firstOrNull { it.id == source.id }?.name ?: "アルバム"
            is WpSource.Folder -> File(source.path).name
            null -> ""
        }
    }
}
