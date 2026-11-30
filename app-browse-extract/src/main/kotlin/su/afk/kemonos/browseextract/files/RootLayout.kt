package su.afk.kemonos.browseextract.files

import su.afk.kemonos.preferences.ui.DownloadFolderMode
import java.io.File

/**
 * The download root and how the downloader lays folders out under it.
 *
 * Only this root is shown: the point of the app is to not mix the downloads
 * with everything else on the phone.
 *
 * @param creatorDepth index of the creator's folder among the path segments
 *                     under [root]; null when the layout has no creator folder.
 */
data class RootLayout(
    val root: File,
    val creatorDepth: Int?,
    /** [root] is the top of storage: its top level also holds folders that are not downloads. */
    val atStorageRoot: Boolean = false,
) {

    /** The creator folder [file] lives under, or null for files outside a creator folder. */
    fun creatorOf(file: File): String? {
        val depth = creatorDepth ?: return null
        val parts = segmentsUnderRoot(file) ?: return null
        /** The creator is a folder: the segment must not be the file's own name. */
        return parts.getOrNull(depth)?.takeIf { parts.size > depth + 1 }
    }

    fun contains(file: File): Boolean = segmentsUnderRoot(file) != null

    /** Path segments of [file] below the root; empty for the root itself, null outside it. */
    fun segmentsUnderRoot(file: File): List<String>? {
        val rootPath = root.absoluteFile.normalize().path
        val path = file.absoluteFile.normalize().path
        if (path == rootPath) return emptyList()
        val prefix = rootPath.trimEnd(File.separatorChar) + File.separator
        if (!path.startsWith(prefix)) return null
        return path.removePrefix(prefix).split(File.separatorChar).filter { it.isNotEmpty() }
    }

    companion object {
        /** Mirrors the downloader's own folder rules (DownloadUtil.buildSubDir). */
        fun creatorDepth(mode: DownloadFolderMode, addServiceName: Boolean): Int? = when (mode) {
            DownloadFolderMode.SITE_CREATOR -> 1
            DownloadFolderMode.CREATOR,
            DownloadFolderMode.CREATOR_POST_ID,
            DownloadFolderMode.CREATOR_POST_TITLE_ID -> if (addServiceName) 1 else 0
            DownloadFolderMode.POST_ID,
            DownloadFolderMode.POST_TITLE_ID -> null
        }
    }
}
