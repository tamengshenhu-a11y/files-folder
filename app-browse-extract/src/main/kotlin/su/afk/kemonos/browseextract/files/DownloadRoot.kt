package su.afk.kemonos.browseextract.files

import android.content.Context
import android.os.Build
import android.os.Environment
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import su.afk.kemonos.download.api.IDownloadStaging
import su.afk.kemonos.pawchive.PawSite
import su.afk.kemonos.pawchive.download.PawSweeper
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.pawchive.storage.PawStorage
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A place downloads were saved before the current save folder.
 *
 * @param from folder to empty.
 * @param into where its contents go, with the same layout below it.
 * @param files how many files it holds now.
 */
data class EarlierPlace(val label: String, val from: File, val into: File, val files: Int)

/**
 * How often Browse and Unpack follow files arriving in the save folder while
 * they are open: often enough to watch a download fill a folder, rarely enough
 * not to redraw a long list for every picture.
 */
internal const val ARRIVALS_EVERY_MS = 3_000L

/** @param renamed moved under a new name because another file already had the name. */
data class MoveReport(val moved: Int, val renamed: Int)

/**
 * The one place Browse and Unpack work in: the save folder for downloads,
 * /storage/emulated/0/<save folder name>/… (this app: Pawchiv).
 *
 * Pawchive can also be set to save at the top of storage itself; then the top
 * level shows download folders only ([TopFolders]).
 *
 * Save folder name, folder layout and placement are Pawchive's download
 * settings, so changing them in the Download menu changes what is shown here.
 */
@Singleton
class DownloadRoot @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val uiSettings: IUiSettingsReader,
    private val pawSettings: PawSettingsStore,
    /** Lazy: the sweeper's finisher reaches this class again through the unpack handler. */
    private val sweeper: dagger.Lazy<PawSweeper>,
    private val staging: IDownloadStaging,
    val topFolders: TopFolders,
) {
    val layout: Flow<RootLayout> = combine(uiSettings.prefs, pawSettings.local) { prefs, local ->
        val name = prefs.downloadRootFolder.ifBlank { PawSite.DOWNLOAD_ROOT }
        RootLayout(
            root = PawStorage.finalRoot(name, local.placeAtStorageRoot),
            creatorDepth = RootLayout.creatorDepth(prefs.downloadFolderMode, prefs.addServiceName),
            atStorageRoot = local.placeAtStorageRoot,
        )
    }.distinctUntilChanged().onEach { lastLayout = it }

    /**
     * The layout as last read, for checks that cannot wait (a tap); null until
     * the first read. Browse keeps reading [layout] while the app is open.
     */
    @Volatile var lastLayout: RootLayout? = null
        private set

    suspend fun current(): RootLayout = layout.first()

    private suspend fun rootName(): String =
        uiSettings.prefs.first().downloadRootFolder.ifBlank { PawSite.DOWNLOAD_ROOT }

    /** Download/<name>/ folders the system downloader used before downloads were staged privately. */
    private suspend fun downloadFolders(): List<File> =
        listOf(rootName(), PawSite.DOWNLOAD_ROOT).distinct().map { PawStorage.downloadsRoot(it) }

    /**
     * Files still lying in Download/<name>/ that [moveLeftovers] would move:
     * ones written in the last minutes are left out, as it leaves them. Reads the disk.
     */
    suspend fun leftInDownloads(): Int {
        val settledBefore = System.currentTimeMillis() - IN_PROGRESS_MS
        return downloadFolders().filter { it.isDirectory }.sumOf { dir ->
            dir.walkTopDown().count { it.isFile && it.lastModified() < settledBefore }
        }
    }

    /**
     * Moves finished downloads out of the private staging folder, when they
     * could not be moved as they finished (no all-files access then).
     * Cheap when the staging folder is empty, as it usually is.
     *
     * @return how many files were moved.
     */
    suspend fun settleStaged(): Int {
        if (!hasAccess()) return 0
        val waiting = staging.root().takeIf { it.isDirectory }?.walkTopDown()?.any { it.isFile } == true
        /** Also finishes an unpack an app update cut off, staged files or not. */
        return sweeper.get().sweepIfIdle(lookInDownloader = waiting)
    }

    /**
     * Moves files out of Download into the save folder, and finished downloads
     * out of the app's private staging folder (unfinished ones stay put).
     *
     * @return how many files were moved.
     */
    suspend fun moveLeftovers(): Int {
        val into = current().root
        var moved = 0
        /**
         * Download/KemonosPawchive is also where the separate Kemonos Pawchive
         * app downloads to. A file written in the last minutes may still be
         * one of its downloads in progress: left alone.
         */
        val settledBefore = System.currentTimeMillis() - IN_PROGRESS_MS
        downloadFolders().filter { it.isDirectory }.forEach { from ->
            from.walkTopDown().filter { it.isFile && it.lastModified() < settledBefore }.toList().forEach { file ->
                if (PawStorage.moveWithoutOverwrite(file, File(into, file.relativeTo(from).path)) != null) moved++
            }
            deleteEmptyFolders(from)
        }
        /** A running queue moves its own finished files, and the rest when it ends. */
        moved += sweeper.get().sweepIfIdle()
        return moved
    }

    /**
     * Where earlier versions saved: Pawchive's own folder (KemonosPawchive) and,
     * after saving at the top of storage, creator folders sitting there.
     * Only places that still hold files. Reads the disk.
     */
    suspend fun earlierPlaces(): List<EarlierPlace> {
        val layout = current()
        val storage = Environment.getExternalStorageDirectory()
        val places = mutableListOf<EarlierPlace>()

        val oldAppFolder = PawStorage.sharedRoot(PawSite.DOWNLOAD_ROOT)
        if (oldAppFolder.absolutePath != layout.root.absolutePath) {
            val count = countFiles(oldAppFolder)
            if (count > 0) places += EarlierPlace(oldAppFolder.name, oldAppFolder, layout.root, count)
        }

        if (!layout.atStorageRoot) {
            storage.listFiles().orEmpty()
                .filter { dir ->
                    dir.isDirectory &&
                        dir.absolutePath != layout.root.absolutePath &&
                        dir.name != PawSite.DOWNLOAD_ROOT &&
                        !TopFolderRules.isSystem(dir.name) &&
                        TopFolderRules.holdsDownloads(dir)
                }
                .sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
                .forEach { dir ->
                    val count = countFiles(dir)
                    if (count > 0) places += EarlierPlace(dir.name, dir, File(layout.root, dir.name), count)
                }
        }
        return places
    }

    /** Moves the chosen places into the save folder, never overwriting. */
    fun moveEarlier(places: List<EarlierPlace>): MoveReport {
        var moved = 0
        var renamed = 0
        places.forEach { place ->
            place.from.walkTopDown().filter { it.isFile }.toList().forEach { file ->
                val wanted = File(place.into, file.relativeTo(place.from).path)
                val result = PawStorage.moveWithoutOverwrite(file, wanted) ?: return@forEach
                moved++
                if (result.name != wanted.name) renamed++
            }
            deleteEmptyFolders(place.from)
        }
        topFolders.forgetDetection()
        return MoveReport(moved, renamed)
    }

    /** Folders shown at the top level. Reads the disk: call off the main thread. */
    fun isShownAtTop(layout: RootLayout, dir: File): Boolean =
        !layout.atStorageRoot || (dir.isDirectory && topFolders.isTarget(dir))

    /** Top-level folders a person could choose to show, with whether each is shown now. Reads the disk. */
    suspend fun topCandidates(): List<Pair<String, Boolean>> {
        val layout = current()
        return layout.root.listFiles().orEmpty()
            /** Android, DCIM and the like stay out of the list unless added before. */
            .filter { it.isDirectory && (!TopFolderRules.isSystem(it.name) || it.name in topFolders.added.value) }
            .sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
            .map { it.name to topFolders.isTarget(it) }
    }

    /**
     * The creator folder of [file], also for downloads that stayed in
     * Download/<name>/ because they finished without all-files access:
     * their archives are unpacked there, and should still find the creator's
     * passwords.
     */
    suspend fun creatorOf(file: File): String? {
        val layout = current()
        layout.creatorOf(file)?.let { return it }
        return downloadFolders().firstNotNullOfOrNull { dir -> layout.copy(root = dir).creatorOf(file) }
    }

    fun hasAccess(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        else -> PawStorage.canWriteSharedRoot()
    }

    fun accessIntent() = PawStorage.manageAccessIntent(context)

    private fun countFiles(dir: File): Int =
        if (!dir.isDirectory) 0 else dir.walkTopDown().count { it.isFile }

    /** Empty folders left behind, deepest first; the folder itself goes too when empty. */
    private fun deleteEmptyFolders(dir: File) {
        dir.walkBottomUp().filter { it.isDirectory }.forEach { if (it.list().isNullOrEmpty()) it.delete() }
    }

    private companion object {
        const val IN_PROGRESS_MS = 3 * 60_000L
    }
}
