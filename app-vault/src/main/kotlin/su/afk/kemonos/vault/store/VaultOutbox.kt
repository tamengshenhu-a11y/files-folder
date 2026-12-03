package su.afk.kemonos.vault.store

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.pawchive.archive.PawUnpackJournal
import su.afk.kemonos.pawchive.storage.PawSaveTarget
import su.afk.kemonos.pawchive.storage.PawStorage
import su.afk.kemonos.vault.extract.Unpacker
import java.io.File
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Where finished downloads wait for their upload: the app's private storage,
 * never the shared storage. Its folders are the vault's folders
 * (outbox/<creator>/<post>/<file> goes to the same path in the vault).
 *
 * Pawchive's finisher moves each download here instead of the save folder
 * ([PawSaveTarget]) and unpacks archives in place, as before. Once a folder is
 * no longer being worked on, [VaultUploader] encrypts each file, uploads it and
 * deletes it here.
 */
@Singleton
class VaultOutbox @Inject constructor(
    @param:ApplicationContext private val context: Context,
    /** Provider: the uploader also reaches back here. */
    private val uploader: Provider<VaultUploader>,
) : PawSaveTarget {

    val root: File = File(context.noBackupFilesDir, "outbox").apply { mkdirs() }

    /** Pawchive's own record of archives cut off while unpacking: the sweeper finishes them. */
    private val journal = PawUnpackJournal(File(context.filesDir, "paw-unpack-pending.txt"))

    /** Folders something is being written into now, with how many writers each. */
    private val busy = HashMap<String, Int>()

    /** Every download goes to the same outbox, whatever the save folder is called. */
    override fun finalRoot(rootName: String): File = root

    /** Private storage needs no permission. */
    override fun canPlace(): Boolean = true

    override fun settingsDescription(): String = context.getString(su.afk.kemonos.vault.R.string.vault_settings_place)

    override fun onPlacing(file: File) = hold(file.absoluteFile.parentFile ?: root)

    override fun onPlaced(file: File) {
        release(file.absoluteFile.parentFile ?: root)
        uploader.get().kick()
    }

    /** Keeps the uploader out of [folder] (and below) until [release]. */
    fun hold(folder: File) {
        synchronized(busy) { busy.merge(folder.absolutePath, 1, Int::plus) }
    }

    fun release(folder: File) {
        synchronized(busy) {
            val key = folder.absolutePath
            val left = (busy[key] ?: 0) - 1
            if (left <= 0) busy.remove(key) else busy[key] = left
        }
    }

    /**
     * Files ready to go up, oldest first: not hidden, not half-written by an
     * unpack, not in a folder being worked on, not an archive whose unpack was
     * cut off (the sweeper unpacks it first).
     */
    fun ready(): List<File> {
        val held = synchronized(busy) { busy.keys.toList() }
        val cut = runCatching { journal.entries().values.map { File(it).absolutePath }.toSet() }.getOrDefault(emptySet())
        return root.walkTopDown()
            .onEnter { dir -> dir == root || (!dir.name.startsWith(".") && !dir.name.endsWith(Unpacker.PARTIAL_SUFFIX)) }
            .filter { it.isFile }
            .filter { file ->
                !file.name.startsWith(".") &&
                    !file.name.endsWith(Unpacker.PARTIAL_SUFFIX) &&
                    file.absolutePath !in cut &&
                    held.none { file.absolutePath.startsWith(it + File.separator) }
            }
            .sortedBy { it.lastModified() }
            .toList()
    }

    /** Files and bytes still waiting, ready or not. */
    fun waiting(): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        root.walkTopDown().filter { it.isFile && !it.name.endsWith(Unpacker.PARTIAL_SUFFIX) }.forEach {
            count++
            bytes += it.length()
        }
        return count to bytes
    }

    /** Vault path of a file here: outbox/a/b/c.jpg -> [a, b, c.jpg]; null outside. */
    fun segmentsOf(file: File): List<String>? {
        val base = root.absolutePath + File.separator
        val path = file.absolutePath
        if (!path.startsWith(base)) return null
        return path.removePrefix(base).split(File.separatorChar).filter { it.isNotEmpty() }
    }

    /** The outbox file for a vault path; a free name if one is there already. */
    fun placeFor(segments: List<String>): File = segments.fold(root) { dir, name -> File(dir, name) }

    /**
     * Moves [file] into the outbox at [segments] (never overwriting), for work
     * done elsewhere (an unpack, an edited picture) that goes into the vault.
     */
    fun put(file: File, segments: List<String>): File? {
        val placed = PawStorage.moveWithoutOverwrite(file, placeFor(segments))
        uploader.get().kick()
        return placed
    }

    fun kick() = uploader.get().kick()

    /** Empty folders left after uploads; the outbox itself stays. */
    fun pruneEmpty() {
        root.walkBottomUp().filter { it.isDirectory && it != root }.forEach { dir ->
            val held = synchronized(busy) { busy.keys.any { it == dir.absolutePath || it.startsWith(dir.absolutePath + File.separator) } }
            if (!held && dir.list().isNullOrEmpty()) dir.delete()
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class VaultOutboxModule {
    /** Pawchive's finisher places downloads into the outbox instead of the shared save folder. */
    @Binds
    abstract fun bindSaveTarget(impl: VaultOutbox): PawSaveTarget
}
