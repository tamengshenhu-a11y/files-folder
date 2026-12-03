package su.afk.kemonos.vault.store

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.crypto.VaultEncryptor
import su.afk.kemonos.vault.crypto.VaultMeta
import su.afk.kemonos.vault.drive.DriveAuthException
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.drive.EncryptedUpload
import su.afk.kemonos.vault.drive.UploadState
import su.afk.kemonos.vault.files.extensionOf
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/** What the upload is doing, for the screens. */
data class UploadProgress(
    val running: Boolean = false,
    /** Files and bytes in the outbox, waiting or being sent. */
    val waitingFiles: Int = 0,
    val waitingBytes: Long = 0,
    val current: String? = null,
    val sent: Long = 0,
    val total: Long = 0,
    /** Files that went up since the app started. */
    val uploaded: Int = 0,
    /** Why the last run stopped, when it did not finish. */
    val problem: String? = null,
)

/**
 * Sends the outbox to Drive, always encrypted.
 *
 * Every file is first written in the vault format ([VaultEncryptor]: contents,
 * name, size, date and small picture, all encrypted with keys only this vault
 * has) into a private temporary file; only that file is uploaded
 * ([EncryptedUpload] refuses anything else), under its encrypted name. When
 * Drive confirms, the plain file is deleted from the phone.
 *
 * A file of the same name and size already in the vault folder is not sent
 * again; another file of the same name gets " (2)" like on the phone.
 *
 * Uploads are resumable: a session cut off by a lost connection or a restart
 * continues from what Drive received, with the same encrypted file.
 */
@Singleton
class VaultUploader @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val session: VaultSession,
    private val index: VaultIndex,
    private val outbox: VaultOutbox,
) {
    private val tempDir = File(context.noBackupFilesDir, "upload-tmp").apply { mkdirs() }
    private val sessions = context.getSharedPreferences("vault_upload_sessions", Context.MODE_PRIVATE)
    private val pass = Mutex()

    private val _progress = MutableStateFlow(UploadProgress())
    val progress: StateFlow<UploadProgress> = _progress.asStateFlow()

    /** Something arrived while a pass ran: run another. */
    private val pending = AtomicBoolean(false)
    /** A worker is enqueued and has not started yet. */
    private val queued = AtomicBoolean(false)

    init {
        session.onKeyChanged { if (session.key() != null) kick() }
    }

    /** Asks for a pass soon, in a foreground worker that waits for the network. */
    fun kick() {
        pending.set(true)
        if (queued.getAndSet(true)) return
        val request = OneTimeWorkRequestBuilder<VaultUploadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun refreshCounts() {
        val (files, bytes) = outbox.waiting()
        _progress.value = _progress.value.copy(waitingFiles = files, waitingBytes = bytes)
    }

    /** Run by [VaultUploadWorker]. false: try again later (network, Drive busy). */
    internal suspend fun runPasses(onProgress: suspend (UploadProgress) -> Unit): Boolean {
        queued.set(false)
        return pass.withLock {
            var ok = true
            do {
                pending.set(false)
                ok = onePass(onProgress)
            } while (ok && pending.get())
            outbox.pruneEmpty()
            refreshCounts()
            _progress.value = _progress.value.copy(running = false, current = null, sent = 0, total = 0)
            ok
        }
    }

    private suspend fun onePass(onProgress: suspend (UploadProgress) -> Unit): Boolean {
        if (session.key() == null || session.place == null) {
            _progress.value = _progress.value.copy(problem = "保管庫が開かれていません（パスフレーズ待ち）。ファイルは端末内で待機しています。")
            return true
        }
        val files = outbox.ready()
        if (files.isEmpty()) {
            _progress.value = _progress.value.copy(problem = null)
            return true
        }
        _progress.value = _progress.value.copy(running = true, problem = null)
        for (file in files) {
            if (!file.isFile) continue
            refreshCounts()
            try {
                uploadOne(file, onProgress)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (auth: DriveAuthException) {
                _progress.value = _progress.value.copy(problem = "Google ドライブの許可が必要です: ${auth.message}")
                return true
            } catch (http: DriveHttpException) {
                _progress.value = _progress.value.copy(problem = "アップロードが中断しました (${http.message})。あとで続けます。")
                if (http.retryable) return false
            } catch (error: Exception) {
                _progress.value = _progress.value.copy(problem = "${file.name}: ${error.message ?: error.javaClass.simpleName}")
            }
        }
        return true
    }

    private suspend fun uploadOne(file: File, onProgress: suspend (UploadProgress) -> Unit) {
        val key = session.key() ?: throw IllegalStateException("vault locked")
        val names = session.nameCipher() ?: throw IllegalStateException("vault locked")
        val segments = outbox.segmentsOf(file) ?: return
        val folderPath = segments.dropLast(1)
        val parent = index.ensureFolder(folderPath)
        val plainSize = file.length()
        val modified = file.lastModified()

        /** Same name and size already in the vault: a repeat download. */
        val tree = index.tree.value
        val known = tree?.childrenOf(parent).orEmpty().filter { !it.folder }
        if (known.any { it.size == plainSize && sameOrNumbered(it.name, file.name) }) {
            file.delete()
            return
        }
        val name = freeName(file.name, known.map { it.name }.toSet())

        val tag = tagOf(segments, plainSize, modified)
        val sealed = File(tempDir, "$tag.pvf")
        var sessionUrl = sessions.getString(tag, null)
        if (!sealed.isFile || sessionUrl == null) {
            sessions.edit().remove(tag).commit()
            sessionUrl = null
            val thumb = Thumbs.of(context, file)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extensionOf(name))
            withContext(Dispatchers.IO) {
                val locked = if (su.afk.kemonos.vault.extract.Unpacker.typeOf(file) != null) {
                    runCatching { su.afk.kemonos.vault.extract.Unpacker.isEncrypted(file) }.getOrNull()
                } else null
                VaultEncryptor(key).encryptFile(file, sealed, VaultMeta(name, plainSize, modified, mime, locked), thumb)
            }
        }
        val upload = EncryptedUpload.of(sealed)
        val total = upload.length
        _progress.value = _progress.value.copy(current = segments.joinToString("/"), sent = 0, total = total)
        onProgress(_progress.value)

        var state: UploadState = if (sessionUrl != null) session.api.uploadStatus(sessionUrl, upload) else UploadState.Expired
        if (state is UploadState.Expired) {
            sessionUrl = session.api.startUpload(
                upload = upload,
                name = names.encrypt(name),
                parent = parent,
                properties = session.propertiesFor(folder = false, plainSize = plainSize),
                modified = modified,
            )
            sessions.edit().putString(tag, sessionUrl).commit()
            state = UploadState.Partial(0)
        }
        while (state is UploadState.Partial) {
            val from = (state as UploadState.Partial).received
            _progress.value = _progress.value.copy(sent = from)
            onProgress(_progress.value)
            state = session.api.uploadChunk(sessionUrl!!, upload, from)
            if (state is UploadState.Expired) {
                /** The session ran out (a week, or Drive dropped it): start over with the same encrypted file. */
                sessions.edit().remove(tag).commit()
                sessionUrl = session.api.startUpload(upload, names.encrypt(name), parent, session.propertiesFor(false, plainSize), modified)
                sessions.edit().putString(tag, sessionUrl).commit()
                state = UploadState.Partial(0)
            }
        }
        val done = state as UploadState.Done
        index.add(done.entry)
        sessions.edit().remove(tag).commit()
        sealed.delete()
        file.delete()
        _progress.value = _progress.value.copy(uploaded = _progress.value.uploaded + 1, sent = total)
        onProgress(_progress.value)
    }

    /** Temporary files of uploads that no longer have their plain file. */
    fun cleanTemp() {
        val live = sessions.all.keys
        tempDir.listFiles().orEmpty().forEach { if (it.nameWithoutExtension !in live && System.currentTimeMillis() - it.lastModified() > 60 * 60_000L) it.delete() }
    }

    private fun tagOf(segments: List<String>, size: Long, modified: Long): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("${segments.joinToString("/")}|$size|$modified".toByteArray())
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val WORK_NAME = "vault-upload"
        const val CHANNEL = "vault_upload"
        const val NOTIFICATION_ID = 61_001

        /** [name] is [wanted], or [wanted] with " (n)" added by [freeName]. */
        fun sameOrNumbered(name: String, wanted: String): Boolean {
            if (name == wanted) return true
            val dot = wanted.lastIndexOf('.')
            val base = if (dot > 0) wanted.substring(0, dot) else wanted
            val ext = if (dot > 0) wanted.substring(dot) else ""
            if (!name.startsWith("$base (") || !name.endsWith(")$ext")) return false
            return name.substring(base.length + 2, name.length - ext.length - 1).toIntOrNull() != null
        }

        /** "a.jpg" -> "a (2).jpg" while [taken] has it. */
        fun freeName(wanted: String, taken: Set<String>): String {
            if (wanted !in taken) return wanted
            val dot = wanted.lastIndexOf('.')
            val base = if (dot > 0) wanted.substring(0, dot) else wanted
            val ext = if (dot > 0) wanted.substring(dot) else ""
            var n = 2
            while ("$base ($n)$ext" in taken) n++
            return "$base ($n)$ext"
        }

        fun ensureChannel(context: Context) {
            context.getSystemService<NotificationManager>()?.createNotificationChannel(
                NotificationChannel(CHANNEL, "Google ドライブへの暗号化アップロード", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }
}

/** Runs [VaultUploader] in the foreground, so a long upload is not cut off when the app leaves the screen. */
@HiltWorker
class VaultUploadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val uploader: VaultUploader,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        runCatching { setForeground(info(UploadProgress(running = true))) }
        var lastShown = 0L
        val ok = uploader.runPasses { progress ->
            val now = System.currentTimeMillis()
            if (now - lastShown > 1_000) {
                lastShown = now
                runCatching { setForeground(info(progress)) }
            }
        }
        uploader.cleanTemp()
        return if (ok) Result.success() else Result.retry()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = info(UploadProgress(running = true))

    private fun info(progress: UploadProgress): ForegroundInfo {
        VaultUploader.ensureChannel(applicationContext)
        val text = when {
            progress.current != null && progress.total > 0 ->
                "${progress.current.substringAfterLast('/')}  ${progress.sent * 100 / progress.total}%"
            else -> "暗号化して送信しています"
        }
        val notification = NotificationCompat.Builder(applicationContext, VaultUploader.CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Google ドライブへ保存中（暗号化）")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply { if (progress.total > 0) setProgress(1000, (progress.sent * 1000 / progress.total).toInt(), false) }
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(VaultUploader.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(VaultUploader.NOTIFICATION_ID, notification)
        }
    }
}
