package su.afk.kemonos.browseextract.files

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which folders at the top of storage are download folders.
 *
 * When downloads go straight to /storage/emulated/0, the top level also holds
 * Android, DCIM, other apps' folders and so on. Browse and Unpack only show
 * the creator folders: those that hold downloads (found by the downloader's
 * naming), plus any the person added, minus any they hid.
 */
object TopFolderRules {

    /** Folders Android and the usual apps keep at the top: never download folders. */
    val SYSTEM = setOf(
        "android", "dcim", "download", "downloads", "pictures", "movies", "music", "documents",
        "alarms", "notifications", "podcasts", "ringtones", "audiobooks", "recordings",
        "screenshots", "lost.dir", "data",
    )

    /** "0012_20260824_title_01.png", "0012_20260824_title_02(001).png", "0012_…_01" folders. */
    private val DOWNLOAD_NAME = Regex("""^\d{4}_\d{8}_""")

    fun isSystem(name: String): Boolean = name.startsWith(".") || name.lowercase() in SYSTEM

    fun looksLikeDownloadName(name: String): Boolean = DOWNLOAD_NAME.containsMatchIn(name)

    fun isTarget(name: String, detected: Boolean, added: Set<String>, hidden: Set<String>): Boolean = when {
        name in hidden -> false
        name in added -> true
        isSystem(name) -> false
        else -> detected
    }

    /**
     * Whether [dir] holds downloads within [depth] levels: creator/post/file is two.
     * Stops at the first match; reads at most [perFolder] names per folder.
     */
    fun holdsDownloads(dir: File, depth: Int = 2, perFolder: Int = 400): Boolean {
        val children = dir.listFiles() ?: return false
        val sample = if (children.size > perFolder) children.copyOfRange(0, perFolder) else children
        if (sample.any { looksLikeDownloadName(it.name) }) return true
        if (depth <= 1) return false
        return sample.any { it.isDirectory && !it.name.startsWith(".") && holdsDownloads(it, depth - 1, perFolder) }
    }
}

/** The person's own choices, and what was found, for the top of storage. */
@Singleton
class TopFolders @Inject constructor(
    @param:ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("top_folders", Context.MODE_PRIVATE)
    private val detectedCache = ConcurrentHashMap<String, Boolean>()

    private val _added = MutableStateFlow(prefs.getStringSet(KEY_ADDED, emptySet()).orEmpty().toSet())
    val added: StateFlow<Set<String>> = _added.asStateFlow()

    private val _hidden = MutableStateFlow(prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty().toSet())
    val hidden: StateFlow<Set<String>> = _hidden.asStateFlow()

    /** Reads the disk the first time per folder name; call off the main thread. */
    fun isTarget(dir: File): Boolean {
        val detected = detectedCache.getOrPut(dir.name) {
            !TopFolderRules.isSystem(dir.name) && TopFolderRules.holdsDownloads(dir)
        }
        return TopFolderRules.isTarget(dir.name, detected, _added.value, _hidden.value)
    }

    /** New downloads may have just turned a folder into a download folder. */
    fun forgetDetection() = detectedCache.clear()

    fun setShown(name: String, shown: Boolean) {
        val detected = detectedCache[name] == true
        val added = _added.value.toMutableSet()
        val hidden = _hidden.value.toMutableSet()
        if (shown) {
            hidden -= name
            if (!detected || TopFolderRules.isSystem(name)) added += name
        } else {
            added -= name
            hidden += name
        }
        prefs.edit().putStringSet(KEY_ADDED, added).putStringSet(KEY_HIDDEN, hidden).apply()
        _added.value = added
        _hidden.value = hidden
    }

    private companion object {
        const val KEY_ADDED = "added"
        const val KEY_HIDDEN = "hidden"
    }
}
