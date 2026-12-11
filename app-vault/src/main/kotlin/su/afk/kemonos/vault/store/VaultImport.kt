package su.afk.kemonos.vault.store

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import su.afk.kemonos.pawchive.PawSite
import su.afk.kemonos.vault.extract.Unpacker
import su.afk.kemonos.vault.ui.formatSize
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/** A file in the folder picked on the phone. */
data class DeviceFile(
    val documentId: String,
    /** Folders below the picked folder, then the file's own name. */
    val relative: List<String>,
    /** Bytes; -1 when the phone does not say. */
    val size: Long,
    /** ms; 0 when the phone does not say. */
    val modified: Long,
)

/** What the picked folder holds, before anything is taken in. */
data class ImportPreview(
    val uri: String,
    val folderName: String,
    val files: Int,
    val bytes: Long,
    /** Files the vault already has at the same place, by whether the folder itself goes in too. */
    val already: Map<Boolean, Int>,
    /** A few files, as paths below the picked folder. */
    val examples: List<List<String>>,
    /** Whether the picked folder itself should become a vault folder (not for a save folder laid out like the vault). */
    val suggestIncludeFolder: Boolean,
)

enum class ImportStage { IDLE, SCANNING, COPYING, WAITING, CONFIRMING, DONE }

data class ImportProgress(
    val running: Boolean = false,
    val stage: ImportStage = ImportStage.IDLE,
    val folderName: String? = null,
    val found: Int = 0,
    val total: Int = 0,
    val totalBytes: Long = 0,
    /** Files looked at so far (copied, skipped or failed). */
    val handled: Int = 0,
    /** Files put into the outbox, to be encrypted and uploaded. */
    val copied: Int = 0,
    val copiedBytes: Long = 0,
    /** Already in the vault or already waiting to go up. */
    val skipped: Int = 0,
    val failed: Int = 0,
    /** Originals taken off the phone once the vault had them. */
    val deleted: Int = 0,
    /** Originals still waiting for their upload before they are taken off. */
    val toDelete: Int = 0,
    /** Originals kept although asked to delete: the vault file could not be matched to them for sure. */
    val kept: Int = 0,
    val current: String? = null,
    /** How it ended, or why it stopped. */
    val message: String? = null,
)

/** The folder picked last, so an import that was cut off goes on with one tap. */
data class ImportFolder(val uri: String, val name: String, val includeFolder: Boolean, val deleteAfter: Boolean)

/** Rules of the import that need no phone, kept apart for the tests. */
object ImportRules {
    /** Save folders of the earlier apps: what is in them is laid out like the vault (creator/post/file). */
    private val SAVE_FOLDERS = setOf("Pawchiv", PawSite.DOWNLOAD_ROOT)

    /** Two times closer than this are the same (file systems keep seconds or less). */
    private const val SAME_TIME_MS = 2_000L

    fun suggestIncludeFolder(folderName: String): Boolean = SAVE_FOLDERS.none { it.equals(folderName, ignoreCase = true) }

    /** Hidden folders and half-made unpacks are not taken in. */
    fun skipFolder(name: String): Boolean = name.startsWith(".") || name.endsWith(Unpacker.PARTIAL_SUFFIX)

    /** Hidden files and downloads still being written are not taken in. */
    fun skipFile(name: String): Boolean =
        name.startsWith(".") ||
            name.endsWith(Unpacker.PARTIAL_SUFFIX) ||
            PARTIAL_ENDINGS.any { name.endsWith(it, ignoreCase = true) }

    private val PARTIAL_ENDINGS = listOf(".part", ".crdownload", ".tmp")

    /** Vault path of a file: its path below the picked folder, with that folder in front when asked. */
    fun segments(folderName: String, relative: List<String>, includeFolder: Boolean): List<String> =
        (if (includeFolder) listOf(folderName) + relative else relative).map(::clean)

    private fun clean(name: String): String {
        val trimmed = name.replace('/', '_').replace('\u0000', '_').trim()
        return if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") "_" else trimmed
    }

    private fun sameFiles(tree: VaultTree?, segments: List<String>, size: Long): List<VNode> {
        if (tree == null || size < 0 || segments.isEmpty()) return emptyList()
        val folder = tree.folderAt(segments.dropLast(1)) ?: return emptyList()
        val name = segments.last()
        return tree.childrenOf(folder).filter { !it.folder && it.size == size && VaultUploader.sameOrNumbered(it.name, name) }
    }

    /** The vault has a file of this name (or a numbered copy) and size at this place: not sent again. */
    fun inVault(tree: VaultTree?, segments: List<String>, size: Long): Boolean = sameFiles(tree, segments, size).isNotEmpty()

    /**
     * Sure enough that the vault holds this very file to take the original off
     * the phone: same place, name and size, and the same time when both know one
     * (an import keeps the file's own time).
     */
    fun safeToDelete(tree: VaultTree?, segments: List<String>, size: Long, modified: Long): Boolean =
        sameFiles(tree, segments, size).any { node -> modified <= 0 || node.modified <= 0 || abs(node.modified - modified) < SAME_TIME_MS }
}

/** Stops an import with a reason for the screen; what was done stays done. */
private class ImportStop(message: String) : Exception(message)

/**
 * Takes files already on the phone into the vault.
 *
 * The person picks a folder with Android's own folder picker (no storage
 * permission: the app sees only that folder). Each file is copied into the
 * outbox at the same path ([VaultOutbox]), and from there goes up like a
 * download: encrypted on the phone, then uploaded ([VaultUploader]).
 *
 * Files the vault already has at the same place (same name and size) are not
 * sent again, so an import cut off part way goes on where it stopped when it
 * is run again. The outbox is kept small: when it holds a lot, copying waits
 * for the upload. When asked, an original is taken off the phone only once
 * the vault shows it.
 */
@Singleton
class VaultImporter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val index: VaultIndex,
    private val outbox: VaultOutbox,
    private val uploader: VaultUploader,
) {
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences("vault_import", Context.MODE_PRIVATE)
    private val tempDir = File(context.noBackupFilesDir, "import-tmp")

    private val _progress = MutableStateFlow(ImportProgress())
    val progress: StateFlow<ImportProgress> = _progress.asStateFlow()

    private val _last = MutableStateFlow(readLast())
    val last: StateFlow<ImportFolder?> = _last.asStateFlow()

    /** One import at a time, whoever runs it (the transfer job or the worker). */
    private val importLock = Mutex()
    /** The import running now, to stop it when the person asks. */
    @Volatile private var activeRun: Job? = null
    /** The person asked to stop: the request is dropped, not resumed. */
    @Volatile private var cancelRequested = false
    /** Goes up with each request, for the transfer job to see it ([serve]). */
    private val requests = MutableStateFlow(0)

    /**
     * Keeps the right to read (and delete in) [uri] across restarts, so an
     * import goes on in the background and can be resumed. The folder picked
     * before is let go.
     */
    fun remember(uri: Uri): Boolean {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val kept = runCatching { resolver.takePersistableUriPermission(uri, flags) }
            .recoverCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            .isSuccess
        val before = _last.value?.uri
        if (kept && before != null && before != uri.toString()) {
            runCatching { resolver.releasePersistableUriPermission(Uri.parse(before), flags) }
        }
        return kept
    }

    /** The last folder, if the app may still read it. */
    fun lastIfReadable(): ImportFolder? {
        val last = _last.value ?: return null
        val held = resolver.persistedUriPermissions.any { it.uri.toString() == last.uri && it.isReadPermission }
        if (!held) {
            prefs.edit().clear().apply()
            _last.value = null
        }
        return _last.value
    }

    /** Reads the folder through, for the screen to show before anything moves. */
    suspend fun preview(uri: Uri, onFound: (Int) -> Unit): ImportPreview = withContext(Dispatchers.IO) {
        val name = folderName(uri)
        val job = coroutineContext
        /** A big folder takes a while: stop reading when the screen lets go. */
        val files = walk(uri, { found -> job.ensureActive(); onFound(found) })
        val tree = index.tree.value
        val already = listOf(false, true).associateWith { include ->
            files.count { ImportRules.inVault(tree, ImportRules.segments(name, it.relative, include), it.size) }
        }
        ImportPreview(
            uri = uri.toString(),
            folderName = name,
            files = files.size,
            bytes = files.sumOf { it.size.coerceAtLeast(0) },
            already = already,
            examples = files.take(3).map { it.relative },
            suggestIncludeFolder = ImportRules.suggestIncludeFolder(name),
        )
    }

    /**
     * Starts (or goes on with) taking [uri] in: in the transfer job on
     * Android 14 and later (no daily time limit), else in a foreground
     * worker. The request is kept until the import ends, so one Android
     * stopped goes on when it runs again.
     */
    fun start(uri: Uri, name: String, includeFolder: Boolean, deleteAfter: Boolean) {
        val folder = ImportFolder(uri.toString(), name, includeFolder, deleteAfter)
        prefs.edit()
            .putString(KEY_URI, folder.uri)
            .putString(KEY_NAME, folder.name)
            .putBoolean(KEY_INCLUDE, includeFolder)
            .putBoolean(KEY_DELETE, deleteAfter)
            .putBoolean(KEY_PENDING, true)
            .commit()
        cancelRequested = false
        _last.value = folder
        if (!importLock.isLocked) _progress.value = ImportProgress(running = true, stage = ImportStage.SCANNING, folderName = name)
        requests.update { it + 1 }
        if (TransferJobs.offer(context, 0, force = true)) {
            /** Wakes a job that waits for files, so it sees the request at once. */
            uploader.kick()
            return
        }
        startWorker()
    }

    private fun startWorker(policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val request = OneTimeWorkRequestBuilder<VaultImportWorker>()
            .apply {
                /** Before Android 12 expedited work runs in a foreground service by itself: not when Android refused one. */
                if (Build.VERSION.SDK_INT >= ForegroundRule.BACKGROUND_LIMIT_SDK || ForegroundPermit.mayStart(context)) {
                    setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                }
            }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
    }

    /**
     * Android refused a worker its foreground service: that one ends at once
     * (WorkManager would keep it as foreground without the service, out of
     * Android's reach) and a plain one goes on in its place.
     */
    internal fun runAgainPlain() = startWorker(ExistingWorkPolicy.REPLACE)

    /**
     * The app came on the screen: a requested import goes into the transfer
     * job (Android 14+, no daily time limit). One a plain worker runs moves
     * there when Android stops that worker.
     */
    fun appShown() {
        if (pendingRequest() != null && !TransferJobs.active) TransferJobs.offer(context, 0, force = true)
    }

    fun cancel() {
        cancelRequested = true
        prefs.edit().putBoolean(KEY_PENDING, false).commit()
        val running = activeRun
        running?.cancel()
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        if (running == null && _progress.value.running) {
            _progress.value = _progress.value.copy(running = false, stage = ImportStage.DONE, current = null, message = "取り込みを中止しました。")
        }
    }

    /** An import is asked for and not finished: the folder and choices it runs with. */
    private fun pendingRequest(): ImportFolder? =
        if (prefs.getBoolean(KEY_PENDING, false)) readLast() else null

    /** An import runs or waits to run: the transfer job stays for it. */
    internal fun busy(): Boolean = importLock.isLocked || pendingRequest() != null

    /**
     * Runs the requested import, if one waits and none runs; false when
     * there was nothing to run here.
     */
    internal suspend fun runPending(onProgress: suspend (ImportProgress) -> Unit): Boolean {
        val request = pendingRequest() ?: return false
        if (!importLock.tryLock()) return false
        try {
            coroutineScope {
                activeRun = coroutineContext[Job]
                run(Uri.parse(request.uri), request.includeFolder, request.deleteAfter, onProgress)
            }
        } catch (cancelled: CancellationException) {
            /** Only the import was stopped (the person asked): the caller (the transfer job) goes on. */
            currentCoroutineContext().ensureActive()
        } finally {
            activeRun = null
            importLock.unlock()
        }
        return true
    }

    /**
     * The check every 15 minutes: an import asked for that nobody runs (a
     * transfer job that never started) runs in a worker.
     */
    internal fun check() {
        if (!TransferJobs.active && !importLock.isLocked && pendingRequest() != null) startWorker()
    }

    /**
     * A worker enqueued by 0.1.7 and earlier carries its folder in its input
     * and knew no kept request: one for the folder picked last is adopted, so
     * an import running when the app was updated goes on.
     */
    internal fun adoptEarlier(uri: String?) {
        if (uri != null && !prefs.contains(KEY_PENDING) && readLast()?.uri == uri) {
            prefs.edit().putBoolean(KEY_PENDING, true).commit()
        }
    }

    /**
     * In the transfer job: runs each import requested while it lives, and
     * one left by a worker Android stopped (looked for every few seconds).
     */
    internal suspend fun serve() {
        while (true) {
            val seen = requests.value
            runPending { }
            withTimeoutOrNull(SERVE_LOOK_MS) { requests.first { it != seen } }
        }
    }

    /** The person stopped the transfer job from the task manager: the import is not resumed by itself. */
    internal fun stoppedByPerson() {
        if (pendingRequest() != null) {
            cancelRequested = true
            prefs.edit().putBoolean(KEY_PENDING, false).commit()
        }
    }

    /**
     * The transfer job ended. An import asked for at its very end (after
     * its last look) runs in a worker; one Android stopped waits for the job
     * to run again, and one the person stopped stays stopped.
     */
    internal fun jobEnded(stoppedByPerson: Boolean) {
        if (!stoppedByPerson && !importLock.isLocked && pendingRequest() != null && !TransferJobs.offer(context, 0)) startWorker()
    }

    /** The request is done with (finished, stopped for a reason, or cancelled): not resumed by itself. */
    private fun requestDone() {
        prefs.edit().putBoolean(KEY_PENDING, false).apply()
    }

    fun dismissMessage() {
        if (!_progress.value.running) _progress.value = ImportProgress()
    }

    /** Run by [VaultImportWorker]. */
    private suspend fun run(uri: Uri, includeFolder: Boolean, deleteAfter: Boolean, onProgress: suspend (ImportProgress) -> Unit) {
        withContext(Dispatchers.IO) {
            tempDir.deleteRecursively()
            tempDir.mkdirs()
        }
        var state = ImportProgress(running = true, stage = ImportStage.SCANNING)
        suspend fun show(next: ImportProgress) {
            state = next
            _progress.value = next
            onProgress(next)
        }
        val waitingDelete = ArrayList<Pending>()
        val emptied = HashSet<List<String>>()
        try {
            val name = withContext(Dispatchers.IO) { folderName(uri) }
            show(state.copy(folderName = name))
            val folders = HashMap<List<String>, String>()
            val files = withContext(Dispatchers.IO) {
                val job = coroutineContext
                walk(uri, onFound = { found -> job.ensureActive(); _progress.value = state.copy(found = found) }, folders = folders)
            }
            show(
                state.copy(
                    stage = ImportStage.COPYING,
                    found = files.size,
                    total = files.size,
                    totalBytes = files.sumOf { it.size.coerceAtLeast(0) },
                ),
            )

            suspend fun confirm() {
                if (!deleteAfter || waitingDelete.isEmpty()) return
                val tree = index.tree.value ?: return
                var deleted = 0
                val iterator = waitingDelete.iterator()
                while (iterator.hasNext()) {
                    val item = iterator.next()
                    if (!ImportRules.safeToDelete(tree, item.segments, item.size, item.file.modified)) continue
                    iterator.remove()
                    if (deleteOriginal(uri, item.file)) {
                        deleted++
                        emptied += item.file.relative.dropLast(1)
                    }
                }
                if (deleted > 0) show(state.copy(deleted = state.deleted + deleted, toDelete = waitingDelete.size))
            }

            /** Waits while the outbox is full or the phone is short of room; the upload makes room. */
            suspend fun waitForRoom(size: Long) {
                var lowest = Long.MAX_VALUE
                var lastChange = System.currentTimeMillis()
                var kicked = false
                var lastKick = 0L
                /** Bytes going up count as progress too: a big file leaves the outbox only once all of it is up. */
                var lastSent = uploader.sentSinceStart()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val waiting = withContext(Dispatchers.IO) { outbox.waiting().second }
                    val need = size.coerceAtLeast(0)
                    /** The copy only: it is encrypted while it is sent, with no second copy. */
                    val roomOnPhone = tempDir.usableSpace > need + DISK_MARGIN
                    val roomInOutbox = waiting == 0L || waiting + need <= OUTBOX_LIMIT
                    if (roomOnPhone && roomInOutbox) return
                    if (waiting == 0L) throw ImportStop("端末の空き容量が足りません（${formatSize(need)} のファイルに、それと少しの空きが要ります）。")
                    val now = System.currentTimeMillis()
                    /** Again every half minute: a request Android dropped is asked for anew ([VaultUploader.kick]). */
                    if (now - lastKick > KICK_EVERY_MS) {
                        uploader.kick()
                        lastKick = now
                    }
                    if (!kicked) {
                        kicked = true
                        show(state.copy(stage = ImportStage.WAITING))
                    }
                    val sentNow = uploader.sentSinceStart()
                    if (waiting < lowest || sentNow > lastSent) {
                        lowest = minOf(lowest, waiting)
                        lastSent = sentNow
                        lastChange = now
                    }
                    if (now - lastChange > STALL_MS) {
                        val why = uploader.progress.value.problem ?: "ネットワークを確かめてください"
                        throw ImportStop("送信が進まないため取り込みを止めました（$why）。")
                    }
                    confirm()
                    delay(POLL_MS)
                }
            }

            for (file in files) {
                currentCoroutineContext().ensureActive()
                val segments = ImportRules.segments(name, file.relative, includeFolder)
                show(state.copy(stage = ImportStage.COPYING, current = file.relative.joinToString("/")))
                val tree = index.tree.value
                val waitingAlready = withContext(Dispatchers.IO) {
                    outbox.placeFor(segments).let { it.isFile && file.size >= 0 && it.length() == file.size }
                }
                when {
                    ImportRules.inVault(tree, segments, file.size) -> {
                        var kept = 0
                        if (deleteAfter) {
                            if (ImportRules.safeToDelete(tree, segments, file.size, file.modified)) {
                                waitingDelete += Pending(file, segments, file.size)
                            } else {
                                kept = 1
                            }
                        }
                        show(state.copy(handled = state.handled + 1, skipped = state.skipped + 1, kept = state.kept + kept))
                    }
                    waitingAlready -> {
                        if (deleteAfter) waitingDelete += Pending(file, segments, file.size)
                        show(state.copy(handled = state.handled + 1, skipped = state.skipped + 1))
                    }
                    else -> {
                        waitForRoom(file.size)
                        show(state.copy(stage = ImportStage.COPYING))
                        val copied = try {
                            copy(uri, file)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (denied: SecurityException) {
                            /** The folder can no longer be read: every other file would fail too. */
                            throw denied
                        } catch (unreadable: Exception) {
                            null
                        }
                        val size = copied?.length() ?: -1
                        val placed = copied?.let { withContext(Dispatchers.IO) { outbox.put(it, segments) } }
                        if (placed == null) {
                            copied?.delete()
                            show(state.copy(handled = state.handled + 1, failed = state.failed + 1))
                        } else {
                            if (deleteAfter) waitingDelete += Pending(file, segments, size)
                            show(
                                state.copy(
                                    handled = state.handled + 1,
                                    copied = state.copied + 1,
                                    copiedBytes = state.copiedBytes + size.coerceAtLeast(0),
                                ),
                            )
                        }
                    }
                }
                if (state.handled % CONFIRM_EVERY == 0) confirm()
                if (deleteAfter) _progress.value = state.copy(toDelete = waitingDelete.size).also { state = it }
            }

            /** Originals go only once the vault shows them, so wait for the upload. */
            if (deleteAfter && waitingDelete.isNotEmpty()) {
                show(state.copy(stage = ImportStage.CONFIRMING, current = null, toDelete = waitingDelete.size))
                uploader.kick()
                var lowest = Long.MAX_VALUE
                var lastChange = System.currentTimeMillis()
                var lastKick = lastChange
                var lastSent = uploader.sentSinceStart()
                while (waitingDelete.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    confirm()
                    if (waitingDelete.isEmpty()) break
                    val waiting = withContext(Dispatchers.IO) { outbox.waiting().second }
                    val now = System.currentTimeMillis()
                    val sentNow = uploader.sentSinceStart()
                    if (waiting < lowest || sentNow > lastSent) {
                        lowest = minOf(lowest, waiting)
                        lastSent = sentNow
                        lastChange = now
                    }
                    if (waiting > 0 && now - lastKick > KICK_EVERY_MS) {
                        uploader.kick()
                        lastKick = now
                    }
                    if (waiting == 0L && !uploader.progress.value.running) {
                        /** Everything went up: what is left could not be matched for sure, and stays. */
                        delay(POLL_MS)
                        confirm()
                        break
                    }
                    if (now - lastChange > STALL_MS) {
                        val why = uploader.progress.value.problem ?: "ネットワークを確かめてください"
                        throw ImportStop("送信が進まないため止めました（$why）。")
                    }
                    delay(POLL_MS)
                }
            }
            val left = waitingDelete.size
            withContext(Dispatchers.IO) { pruneEmptied(uri, emptied, folders) }
            requestDone()
            show(
                state.copy(
                    running = false,
                    stage = ImportStage.DONE,
                    current = null,
                    toDelete = 0,
                    kept = state.kept + left,
                    message = summary(state, deleteAfter, left),
                ),
            )
        } catch (cancelled: CancellationException) {
            _progress.value = state.copy(
                running = false,
                stage = ImportStage.DONE,
                current = null,
                message = if (cancelRequested || !prefs.getBoolean(KEY_PENDING, false)) {
                    "取り込みを中止しました。送信待ちに入った ${state.copied} 件はそのまま送られます。「続きから取り込む」で残りを取り込めます。"
                } else {
                    /** Android stopped it: it goes on by itself when it runs again. */
                    "取り込みが Android に一時停止されました。再開されると続きから取り込みます（「続きから取り込む」でもすぐ再開できます）。"
                },
            )
            throw cancelled
        } catch (stop: ImportStop) {
            requestDone()
            show(state.copy(running = false, stage = ImportStage.DONE, current = null, message = stop.message + RESUME_NOTE))
        } catch (denied: SecurityException) {
            requestDone()
            show(
                state.copy(
                    running = false,
                    stage = ImportStage.DONE,
                    current = null,
                    message = "フォルダを読む許可がなくなりました。もう一度「フォルダを選ぶ」から選んでください。",
                ),
            )
        } catch (error: Exception) {
            requestDone()
            show(
                state.copy(
                    running = false,
                    stage = ImportStage.DONE,
                    current = null,
                    message = "取り込みが止まりました: ${error.message ?: error.javaClass.simpleName}$RESUME_NOTE",
                ),
            )
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { tempDir.listFiles()?.forEach { it.delete() } }
        }
    }

    private fun summary(state: ImportProgress, deleteAfter: Boolean, left: Int): String = buildString {
        append("取り込みが終わりました: ${state.copied} 件（${formatSize(state.copiedBytes)}）を送信待ちに入れました。")
        append("暗号化して順に Google ドライブへ送ります。")
        if (state.skipped > 0) append("\n保管庫にすでにあるか送信待ちの ${state.skipped} 件は、もう一度は送りません。")
        if (state.failed > 0) append("\n読めなかった ${state.failed} 件は取り込めませんでした。")
        if (deleteAfter) {
            append("\n端末から消した元のファイル: ${state.deleted} 件。")
            val kept = state.kept + left
            if (kept > 0) append("保管庫のファイルと確実に同じだと確かめられなかった $kept 件は、端末に残しました。")
        }
    }

    private data class Pending(val file: DeviceFile, val segments: List<String>, val size: Long)

    private fun folderName(tree: Uri): String {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val shown = runCatching {
            resolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return shown?.takeIf { it.isNotBlank() } ?: rootId.substringAfterLast(':').substringAfterLast('/').ifBlank { "端末" }
    }

    /** Every file below the picked folder, by path. [folders] gets each folder's document id. */
    private fun walk(tree: Uri, onFound: (Int) -> Unit, folders: MutableMap<List<String>, String>? = null): List<DeviceFile> {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val out = ArrayList<DeviceFile>()
        val stack = ArrayDeque<Pair<String, List<String>>>().apply { add(rootId to emptyList()) }
        folders?.put(emptyList(), rootId)
        var lastShown = 0
        while (stack.isNotEmpty()) {
            val (docId, path) = stack.removeLast()
            if (path.size > MAX_DEPTH) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            resolver.query(children, PROJECTION, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == Document.MIME_TYPE_DIR) {
                        if (!ImportRules.skipFolder(name)) {
                            stack.add(id to path + name)
                            folders?.put(path + name, id)
                        }
                    } else if (!ImportRules.skipFile(name)) {
                        out += DeviceFile(
                            documentId = id,
                            relative = path + name,
                            size = if (c.isNull(3)) -1 else c.getLong(3),
                            modified = if (c.isNull(4)) 0 else c.getLong(4),
                        )
                    }
                }
            }
            if (out.size - lastShown >= 50 || stack.isEmpty()) {
                lastShown = out.size
                onFound(out.size)
            }
        }
        return out.sortedWith(compareBy(PATH_ORDER) { it.relative })
    }

    private suspend fun copy(tree: Uri, file: DeviceFile): File = withContext(Dispatchers.IO) {
        tempDir.mkdirs()
        val temp = File(tempDir, "in-${System.nanoTime()}")
        try {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, file.documentId)
            val input = resolver.openInputStream(doc) ?: throw java.io.IOException("cannot open")
            input.use { source ->
                FileOutputStream(temp).use { sink ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = source.read(buffer)
                        if (read < 0) break
                        sink.write(buffer, 0, read)
                    }
                    sink.fd.sync()
                }
            }
            if (file.modified > 0) temp.setLastModified(file.modified)
            temp
        } catch (error: Throwable) {
            temp.delete()
            throw error
        }
    }

    private fun deleteOriginal(tree: Uri, file: DeviceFile): Boolean = runCatching {
        DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, file.documentId))
    }.getOrDefault(false)

    /** Folders left empty by taking originals off, deepest first; never the picked folder itself. */
    private fun pruneEmptied(tree: Uri, emptied: Set<List<String>>, folders: Map<List<String>, String>) {
        val candidates = HashSet<List<String>>()
        emptied.forEach { path -> for (n in 1..path.size) candidates += path.take(n) }
        candidates.sortedByDescending { it.size }.forEach { path ->
            val id = folders[path] ?: return@forEach
            val empty = runCatching {
                resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
                    ?.use { it.count == 0 } ?: false
            }.getOrDefault(false)
            if (empty) runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
        }
    }

    private fun readLast(): ImportFolder? {
        val uri = prefs.getString(KEY_URI, null) ?: return null
        return ImportFolder(
            uri = uri,
            name = prefs.getString(KEY_NAME, null).orEmpty(),
            includeFolder = prefs.getBoolean(KEY_INCLUDE, false),
            deleteAfter = prefs.getBoolean(KEY_DELETE, false),
        )
    }

    companion object {
        const val WORK_NAME = "vault-import"
        const val NOTIFICATION_ID = 61_002
        internal const val KEY_URI = "uri"
        internal const val KEY_NAME = "name"
        internal const val KEY_INCLUDE = "include_folder"
        internal const val KEY_DELETE = "delete_after"
        /** An import asked for and not finished (kept across restarts of the app). */
        private const val KEY_PENDING = "pending"

        /** Copies wait while the outbox holds this much. */
        private const val OUTBOX_LIMIT = 512L * 1024 * 1024
        /** Room left free on the phone besides what a file needs. */
        private const val DISK_MARGIN = 256L * 1024 * 1024
        /** The upload made no room for this long: stop and say why (longer than the upload's longest wait after a cut). */
        private const val STALL_MS = 30 * 60_000L
        private const val POLL_MS = 3_000L
        /** While waiting for the upload: asked for again this often. */
        private const val KICK_EVERY_MS = 30_000L
        /** The transfer job looks for an import nobody runs this often. */
        private const val SERVE_LOOK_MS = 15_000L
        private const val CONFIRM_EVERY = 20
        private const val MAX_DEPTH = 64
        private const val RESUME_NOTE = "\n「続きから取り込む」を押すと、残りから再開します（取り込み済みのものは飛ばします）。"

        private val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )

        /** Folder by folder, names as a person would sort them. */
        private val PATH_ORDER = Comparator<List<String>> { a, b ->
            for (i in 0 until minOf(a.size, b.size)) {
                val c = String.CASE_INSENSITIVE_ORDER.compare(a[i], b[i])
                if (c != 0) return@Comparator c
            }
            a.size - b.size
        }
    }
}

/** Runs an import in the foreground, so a long one goes on when the app leaves the screen. */
@HiltWorker
class VaultImportWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val importer: VaultImporter,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        importer.adoptEarlier(inputData.getString(VaultImporter.KEY_URI))
        /** The transfer job runs it (or ran it already): nothing to do here. */
        if (TransferJobs.active || !importer.busy()) return Result.success()
        /**
         * A foreground service only where Android allows one ([ForegroundPermit]);
         * else a plain run, which Android stops after some minutes and
         * WorkManager starts again (the import goes on where it was).
         */
        val foreground = ForegroundPermit.mayStart(applicationContext)
        if (foreground && !show(ImportProgress(running = true))) {
            ForegroundPermit.refused(applicationContext)
            importer.runAgainPlain()
            return Result.success()
        }
        var lastShown = 0L
        try {
            importer.runPending { progress ->
                val now = System.currentTimeMillis()
                if (foreground && now - lastShown > DeviceLoad.notificationGapMs(TransferJobs.visible)) {
                    lastShown = now
                    show(progress)
                }
            }
        } catch (stopped: CancellationException) {
            if (isStopped) {
                when (stopReason) {
                    /** The 6 hours of Android 15: plain runs until the app is opened. */
                    WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> ForegroundPermit.refused(applicationContext)
                    /** Stopped from the task manager: not resumed by itself. */
                    WorkInfo.STOP_REASON_USER -> importer.stoppedByPerson()
                }
            }
            throw stopped
        }
        return Result.success()
    }

    private suspend fun show(progress: ImportProgress): Boolean = runCatching { setForeground(info(progress)) }.isSuccess

    override suspend fun getForegroundInfo(): ForegroundInfo = info(ImportProgress(running = true))

    private fun info(progress: ImportProgress): ForegroundInfo {
        VaultUploader.ensureChannel(applicationContext)
        val text = when (progress.stage) {
            ImportStage.SCANNING -> "フォルダを読んでいます（${progress.found} 件）"
            ImportStage.WAITING -> "送信の空きを待っています（${progress.handled} / ${progress.total}）"
            ImportStage.CONFIRMING -> "送信済みの元ファイルを消しています（残り ${progress.toDelete} 件）"
            else -> "${progress.handled} / ${progress.total}  ${progress.current?.substringAfterLast('/').orEmpty()}"
        }
        val notification = NotificationCompat.Builder(applicationContext, VaultUploader.CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("端末のファイルを保管庫へ取り込み中")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply { if (progress.total > 0) setProgress(progress.total, progress.handled, false) }
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(VaultImporter.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(VaultImporter.NOTIFICATION_ID, notification)
        }
    }
}
