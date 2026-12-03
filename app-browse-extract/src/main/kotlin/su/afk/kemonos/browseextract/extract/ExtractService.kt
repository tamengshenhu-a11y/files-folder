package su.afk.kemonos.browseextract.extract

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import su.afk.kemonos.browseextract.files.DownloadRoot
import su.afk.kemonos.pawchive.settings.PawSettingsStore
import su.afk.kemonos.utils.download.TextFiles
import su.afk.kemonos.utils.download.ZipPasswordCandidates
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** How unpacking is set up by default. The dialog can change it per archive. */
data class ExtractSettings(
    val layout: Layout = Layout.SAME_NAME_FOLDER,
    val flatten: Boolean = false,
    val deleteArchive: Boolean = true,
    /** On by default: files out of an archive are named like the downloads around them. */
    val renameLikeDownloads: Boolean = true,
)

fun ExtractSettings.toOptions() = UnpackOptions(layout, flatten, deleteArchive, renameLikeDownloads)

/** Progress of the one unpack that is running, for the screen. */
data class RunningUnpack(val archive: String, val done: Int, val total: Int)

/**
 * Unpacking as the app does it, both from the Unpack menu and right after a
 * download finishes.
 *
 * Passwords are tried in this order: what the person just typed, what worked
 * before for the same creator, then what can be read out of the post and the
 * .txt files next to the archive. The one that works is written down for the
 * creator.
 *
 * One archive at a time: two unpacks writing into the same folder could both
 * pick the same free name.
 */
@Singleton
class ExtractService @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val root: DownloadRoot,
    private val pawSettings: PawSettingsStore,
) {
    val passwords = PasswordBook(FileTextStore(File(context.filesDir, "passwords.json")))
    val ledger = ExtractedLedger(FileTextStore(File(context.filesDir, "extracted.json")))

    /** Locked or not, per archive, for the Unpack list and the Browse notches alike. */
    val checks = ArchiveChecks()

    private val prefs = context.getSharedPreferences("extract_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<ExtractSettings> = _settings.asStateFlow()

    private val _running = MutableStateFlow<RunningUnpack?>(null)
    val running: StateFlow<RunningUnpack?> = _running.asStateFlow()

    private val lock = Mutex()

    /** Goes up after every successful unpack, so lists refresh after one that ran in the background. */
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    /** Writes to disk; call off the main thread. */
    fun updateSettings(transform: (ExtractSettings) -> ExtractSettings) {
        val next = transform(_settings.value)
        prefs.edit()
            .putString(KEY_LAYOUT, next.layout.name)
            .putBoolean(KEY_FLATTEN, next.flatten)
            .putBoolean(KEY_RENAME, next.renameLikeDownloads)
            .commit()
        /** Deleting after unpacking is Pawchive's own setting: one switch for both paths. */
        pawSettings.setDeleteArchiveAfterExtract(next.deleteArchive)
        _settings.value = readSettings()
    }

    suspend fun creatorOf(archive: File): String? = root.creatorOf(archive)

    suspend fun unpack(
        archive: File,
        options: UnpackOptions,
        typed: List<String> = emptyList(),
        postTexts: List<String> = emptyList(),
        cancelled: () -> Boolean = { false },
    ): UnpackResult = lock.withLock {
        withContext(Dispatchers.IO) {
            val creator = creatorOf(archive)
            val candidates = candidates(archive, creator, typed, postTexts)
            val size = archive.length()
            _running.value = RunningUnpack(archive.absolutePath, 0, 0)
            try {
                val result = Unpacker.unpack(
                    archive = archive,
                    candidates = candidates,
                    options = options,
                    progress = { done, total -> _running.value = RunningUnpack(archive.absolutePath, done, total) },
                    cancelled = cancelled,
                )
                if (result is UnpackResult.Done) {
                    if (creator != null && result.password.isNotEmpty()) passwords.remember(creator, result.password)
                    if (!options.deleteArchive) {
                        ledger.record(archive.absolutePath, size, result.target.absolutePath, result.written + result.skipped)
                    }
                    _changes.value++
                }
                result
            } finally {
                _running.value = null
            }
        }
    }

    /** With the current default settings. */
    suspend fun unpackWithDefaults(
        archive: File,
        typed: List<String> = emptyList(),
        postTexts: List<String> = emptyList(),
    ): UnpackResult {
        val s = settings.value.copy(deleteArchive = pawSettings.read().deleteArchiveAfterExtract)
        return unpack(archive, s.toOptions(), typed, postTexts)
    }

    fun candidates(archive: File, creator: String?, typed: List<String>, postTexts: List<String>): List<String> {
        val beside = archive.absoluteFile.parentFile?.listFiles().orEmpty()
            .filter { it.isFile && it.extension.equals("txt", ignoreCase = true) }
            .mapNotNull { TextFiles.read(it) }
        return PasswordBook.candidates(
            typed = typed,
            own = passwords.passwordsFor(creator),
            fromTexts = ZipPasswordCandidates.from(postTexts + beside),
            /** Filed under another name, or the archive is outside the download folder and has no creator. */
            others = passwords.allPasswords(),
        )
    }

    private fun readSettings() = ExtractSettings(
        layout = prefs.getString(KEY_LAYOUT, null)
            ?.let { runCatching { Layout.valueOf(it) }.getOrNull() }
            ?: Layout.SAME_NAME_FOLDER,
        flatten = prefs.getBoolean(KEY_FLATTEN, false),
        deleteArchive = pawSettings.read().deleteArchiveAfterExtract,
        renameLikeDownloads = prefs.getBoolean(KEY_RENAME, true),
    )

    private companion object {
        const val KEY_LAYOUT = "layout"
        const val KEY_FLATTEN = "flatten"
        const val KEY_RENAME = "rename_like_downloads"
    }
}
