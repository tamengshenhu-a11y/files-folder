package su.afk.kemonos.vault.files

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import su.afk.kemonos.preferences.ui.IUiSettingsReader
import su.afk.kemonos.vault.store.VNode
import su.afk.kemonos.vault.store.VaultIndex
import su.afk.kemonos.vault.store.VaultOutbox
import su.afk.kemonos.vault.store.VaultSession
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How the menus name places in the vault.
 *
 * Every menu worked on paths under the save folder before. The vault keeps
 * those paths, under a root that is not a folder on the phone:
 * "/Pawchive Vault/<creator>/<post>/<file>". Nothing is ever read or written
 * at such a path; [VaultRoot] turns it into the Drive item.
 */
object VaultPaths {
    val ROOT: File = File("/" + VaultSession.ROOT_NAME)

    fun isVirtual(file: File): Boolean = isVirtual(file.path)

    fun isVirtual(path: String): Boolean = path == ROOT.path || path.startsWith(ROOT.path + "/")

    /** Segments below the root; empty for the root, null for any other path. */
    fun segments(file: File): List<String>? = segments(file.path)

    fun segments(path: String): List<String>? {
        if (path == ROOT.path) return emptyList()
        if (!path.startsWith(ROOT.path + "/")) return null
        return path.removePrefix(ROOT.path + "/").split('/').filter { it.isNotEmpty() }
    }

    fun fileOf(segments: List<String>): File = segments.fold(ROOT) { dir, name -> File(dir, name) }

    fun pathOf(segments: List<String>): String = fileOf(segments).path
}

/**
 * The vault as the menus see it: its layout (where the creator folder is) and
 * the way from a path to the item on Drive.
 */
@Singleton
class VaultRoot @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val uiSettings: IUiSettingsReader,
    val index: VaultIndex,
    val outbox: VaultOutbox,
    val session: VaultSession,
) {
    val layout: Flow<RootLayout> = uiSettings.prefs.map { prefs ->
        RootLayout(
            root = VaultPaths.ROOT,
            creatorDepth = RootLayout.creatorDepth(prefs.downloadFolderMode, prefs.addServiceName),
        )
    }.distinctUntilChanged().onEach { lastLayout = it }

    @Volatile var lastLayout: RootLayout? = null
        private set

    suspend fun current(): RootLayout = layout.first()

    private val workBase = File(context.noBackupFilesDir, "work").apply { mkdirs() }

    /**
     * A fresh private folder for work that needs real files (an unpack, the
     * layer editor). The vault path is mirrored below it, so
     * work/<id>/<creator>/<post>/x.zip is the vault's <creator>/<post>/x.zip.
     */
    fun newWorkDir(): File = File(workBase, UUID.randomUUID().toString()).apply { mkdirs() }

    /** Work folders left by a run that was cut off (the app was closed). */
    fun clearWork(olderThanMs: Long = 0) {
        val now = System.currentTimeMillis()
        workBase.listFiles().orEmpty().forEach { if (now - it.lastModified() >= olderThanMs) it.deleteRecursively() }
    }

    /**
     * Vault path segments of a file wherever it is: a vault path, a file in
     * the outbox, or one in a work folder.
     */
    fun segmentsOf(file: File): List<String>? {
        VaultPaths.segments(file)?.let { return it }
        outbox.segmentsOf(file.absoluteFile)?.let { return it }
        val base = workBase.absolutePath + File.separator
        val path = file.absolutePath
        if (path.startsWith(base)) {
            return path.removePrefix(base).split(File.separatorChar).filter { it.isNotEmpty() }.drop(1)
        }
        return null
    }

    /** The vault path for any of those. */
    fun virtualOf(file: File): File? = segmentsOf(file)?.let(VaultPaths::fileOf)

    suspend fun creatorOf(file: File): String? {
        val segments = segmentsOf(file) ?: return null
        return current().creatorOf(VaultPaths.fileOf(segments))
    }

    /** The Drive item at a vault path, by the index. */
    fun nodeAt(segments: List<String>): VNode? {
        val tree = index.tree.value ?: return null
        if (segments.isEmpty()) return null
        val parent = tree.folderAt(segments.dropLast(1)) ?: return null
        return tree.childNamed(parent, segments.last())
    }

    fun nodeOf(file: File): VNode? = segmentsOf(file)?.let(::nodeAt)

    fun nodeOf(path: String): VNode? = VaultPaths.segments(path)?.let(::nodeAt)

    fun isOpen(): Boolean = session.key() != null && index.tree.value != null
}

/**
 * The vault for code that has no injection: the wallpaper's static helpers and
 * its service. Set once by the application at start.
 */
object VaultDirectory {
    @Volatile var root: VaultRoot? = null

    /** Folders and files directly in a vault folder, as vault paths; null when not open. */
    fun list(path: String): Pair<List<String>, List<String>>? {
        val r = root ?: return null
        val segments = VaultPaths.segments(path) ?: return null
        val tree = r.index.tree.value ?: return null
        val folder = tree.folderAt(segments) ?: return emptyList<String>() to emptyList()
        val (dirs, files) = tree.childrenOf(folder).partition { it.folder }
        return dirs.map { VaultPaths.pathOf(segments + it.name) } to files.map { VaultPaths.pathOf(segments + it.name) }
    }

    /** Every file below a vault folder, as vault paths. */
    fun filesUnder(path: String): List<String> {
        val r = root ?: return emptyList()
        val segments = VaultPaths.segments(path) ?: return emptyList()
        val tree = r.index.tree.value ?: return emptyList()
        val folder = tree.folderAt(segments) ?: return emptyList()
        return tree.filesUnder(folder).mapNotNull { node -> tree.pathOf(node.id)?.let(VaultPaths::pathOf) }
    }

    fun exists(path: String): Boolean = root?.nodeOf(path) != null

    /** A content:// address other code can open for a vault path (decrypted as read). */
    fun contentUri(context: Context, path: String): android.net.Uri? {
        val node = root?.nodeOf(path) ?: return null
        return su.afk.kemonos.vault.store.VaultProvider.uriFor(context, node.id, node.name)
    }

    /** [ref] as something the platform can open: vault paths become content:// addresses. */
    fun playable(context: Context, ref: String): String =
        if (VaultPaths.isVirtual(ref)) contentUri(context, ref)?.toString() ?: ref else ref
}
