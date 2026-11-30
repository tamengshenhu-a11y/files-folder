package su.afk.kemonos.browseextract.extract

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * What a look at each archive's headers found, kept by path, size and time:
 * a rescan of the Unpack menu or a Browse folder only opens archives that are
 * new or have changed since.
 *
 * Never [ArchiveStatus.DONE]: whether an archive was unpacked is the ledger's
 * to say, and it changes without the file changing.
 */
class ArchiveChecks(private val look: (File) -> ArchiveStatus = ::lookAt) {

    private data class Seen(val size: Long, val modified: Long, val status: ArchiveStatus)

    private val seen = ConcurrentHashMap<String, Seen>()

    /** Reads the archive's headers the first time, and again only once its size or time changes. */
    fun statusOf(file: File, size: Long = file.length(), modified: Long = file.lastModified()): ArchiveStatus {
        val key = file.absolutePath
        seen[key]?.takeIf { it.size == size && it.modified == modified }?.let { return it.status }
        val status = look(file)
        seen[key] = Seen(size, modified, status)
        return status
    }

    companion object {
        fun lookAt(file: File): ArchiveStatus = when {
            Unpacker.typeOf(file) == ArchiveType.RAR && Unpacker.isRar5(file) -> ArchiveStatus.UNSUPPORTED
            else -> when (Unpacker.isEncrypted(file)) {
                true -> ArchiveStatus.LOCKED
                false -> ArchiveStatus.OPEN
                null -> ArchiveStatus.UNREADABLE
            }
        }
    }
}
