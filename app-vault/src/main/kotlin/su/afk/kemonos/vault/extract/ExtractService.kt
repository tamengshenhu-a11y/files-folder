package su.afk.kemonos.vault.extract

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.files.VaultRoot
import su.afk.kemonos.vault.files.VaultPaths
import su.afk.kemonos.vault.store.VaultCache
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
    private val root: VaultRoot,
    private val pawSettings: PawSettingsStore,
    private val cache: VaultCache,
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

    /**
     * Unpacks an archive lying on the phone: a download in the outbox, unpacked
     * in place before it goes up (its folder is held back from the upload
     * meanwhile).
     */
    suspend fun unpack(
        archive: File,
        options: UnpackOptions,
        typed: List<String> = emptyList(),
        postTexts: List<String> = emptyList(),
        cancelled: () -> Boolean = { false },
    ): UnpackResult = lock.withLock { unpackLocal(archive, options, typed, postTexts, cancelled, ledgerKey = archive.absolutePath) }

    /**
     * Unpacks an archive of the vault ([archive] is its vault path).
     *
     * The archive (and the other parts of a split RAR, and the .txt files
     * beside it, for passwords) is decrypted into a private work folder that
     * mirrors the vault path; it is unpacked there; what comes out goes to the
     * outbox, so it is encrypted and uploaded into the same vault folder; the
     * work folder is deleted. With "delete the archive" on, the archive goes
     * to the Drive trash.
     */
    suspend fun unpackVault(
        archive: File,
        options: UnpackOptions,
        typed: List<String> = emptyList(),
        cancelled: () -> Boolean = { false },
    ): UnpackResult = lock.withLock {
        val segments = root.segmentsOf(archive) ?: return@withLock UnpackResult.Failed("保管庫のファイルではありません")
        val tree = root.index.tree.value ?: return@withLock UnpackResult.Failed("保管庫が開かれていません")
        val node = root.nodeAt(segments) ?: return@withLock UnpackResult.Failed("保管庫にファイルが見つかりません（再読み込みしてください）")
        val folderId = tree.folderAt(segments.dropLast(1)) ?: return@withLock UnpackResult.Failed("フォルダが見つかりません")
        val work = root.newWorkDir()
        try {
            _running.value = RunningUnpack(archive.path, 0, 0)
            val here = segments.dropLast(1).fold(work) { dir, name -> File(dir, name) }.apply { mkdirs() }
            val siblings = tree.childrenOf(folderId).filter { !it.folder }
            val local = File(here, node.name)
            withContext(Dispatchers.IO) {
                cache.materialize(node.id, local) { done, total -> _running.value = RunningUnpack(archive.path, -1, if (total > 0) (done * 100 / total).toInt() else 0) }
                /** The other volumes of a split RAR. */
                val base = Unpacker.baseName(local)
                siblings.filter { it.id != node.id && Unpacker.isLaterRarVolume(it.name) && Unpacker.baseName(File(it.name)) == base }
                    .forEach { cache.materialize(it.id, File(here, it.name)) }
                /** Small texts beside the archive often hold its password. */
                siblings.filter { it.name.endsWith(".txt", ignoreCase = true) && it.size in 0..TEXT_LIMIT }
                    .forEach { runCatching { cache.materialize(it.id, File(here, it.name)) } }
            }
            val before = here.walkTopDown().filter { it.isFile }.map { it.absolutePath }.toSet()
            val result = unpackLocal(local, options.copy(deleteArchive = false), typed, emptyList(), cancelled, ledgerKey = null)
            if (result is UnpackResult.Done) {
                withContext(Dispatchers.IO) {
                    /** Everything new in the work folder goes up, at the same place in the vault. */
                    work.walkTopDown().filter { it.isFile && it.absolutePath !in before && !it.name.endsWith(Unpacker.PARTIAL_SUFFIX) }
                        .toList()
                        .forEach { file -> root.segmentsOf(file)?.let { root.outbox.put(file, it) } }
                }
                if (options.deleteArchive) {
                    runCatching {
                        root.index.trash(node.id)
                        siblings.filter { it.id != node.id && Unpacker.isLaterRarVolume(it.name) && Unpacker.baseName(File(it.name)) == Unpacker.baseName(local) }
                            .forEach { root.index.trash(it.id) }
                        cache.forget(node.id)
                    }
                } else {
                    ledger.record(node.id, node.size, VaultPaths.pathOf(root.segmentsOf(result.target).orEmpty()), result.written + result.skipped)
                }
                UnpackResult.Done(result.written, result.skipped, root.virtualOf(result.target) ?: result.target, result.password)
            } else {
                if (result is UnpackResult.NeedsPassword) lockedIds += node.id
                result
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            UnpackResult.Failed(error.message ?: error.javaClass.simpleName)
        } finally {
            _running.value = null
            /** Also when the screen was left half-way: decrypted files must not stay on the phone. */
            withContext(NonCancellable + Dispatchers.IO) { work.deleteRecursively() }
        }
    }

    /**
     * Whether a vault archive needs a password: known from a try here, or
     * from what it said when it was uploaded. null: not known.
     */
    suspend fun lockedInVault(archive: File): Boolean? {
        val node = root.nodeOf(archive) ?: return null
        if (node.id in lockedIds) return true
        return cache.head(node.id)?.meta?.locked
    }

    /** Vault archives that asked for a password the last time they were tried. */
    val lockedIds: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    private suspend fun unpackLocal(
        archive: File,
        options: UnpackOptions,
        typed: List<String>,
        postTexts: List<String>,
        cancelled: () -> Boolean,
        ledgerKey: String?,
    ): UnpackResult {
        /** Downloads in the outbox: their folder stays out of the upload until the unpack is over. */
        val held = archive.absoluteFile.parentFile?.takeIf { root.outbox.segmentsOf(archive.absoluteFile) != null }
        held?.let(root.outbox::hold)
        try {
            return unpackHeld(archive, options, typed, postTexts, cancelled, ledgerKey)
        } finally {
            held?.let(root.outbox::release)
            if (held != null) root.outbox.kick()
        }
    }

    private suspend fun unpackHeld(
        archive: File,
        options: UnpackOptions,
        typed: List<String>,
        postTexts: List<String>,
        cancelled: () -> Boolean,
        ledgerKey: String?,
    ): UnpackResult =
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
                    if (!options.deleteArchive && ledgerKey != null) {
                        ledger.record(ledgerKey, size, result.target.absolutePath, result.written + result.skipped)
                    }
                    _changes.value++
                }
                result
            } finally {
                _running.value = null
            }
        }

    /** With the current default settings. */
    suspend fun unpackWithDefaults(
        archive: File,
        typed: List<String> = emptyList(),
        postTexts: List<String> = emptyList(),
    ): UnpackResult {
        val s = settings.value.copy(deleteArchive = pawSettings.read().deleteArchiveAfterExtract)
        if (VaultPaths.isVirtual(archive)) return unpackVault(archive, s.toOptions(), typed)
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
        const val TEXT_LIMIT = 256L * 1024
        const val KEY_LAYOUT = "layout"
        const val KEY_FLATTEN = "flatten"
        const val KEY_RENAME = "rename_like_downloads"
    }
}
