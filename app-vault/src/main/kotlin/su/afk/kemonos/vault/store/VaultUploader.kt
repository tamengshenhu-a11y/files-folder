package su.afk.kemonos.vault.store

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.crypto.SealedPlan
import su.afk.kemonos.vault.crypto.VaultMeta
import su.afk.kemonos.vault.drive.DriveAuthException
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.drive.TransferMemory
import su.afk.kemonos.vault.drive.VaultTransfer
import su.afk.kemonos.vault.files.extensionOf
import su.afk.kemonos.vault.ui.formatSize
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** What the upload is doing, for the screens. */
data class UploadProgress(
    val running: Boolean = false,
    /** Files and bytes in the outbox, waiting or being sent. */
    val waitingFiles: Int = 0,
    val waitingBytes: Long = 0,
    /** One of the files going up now (the latest to start). */
    val current: String? = null,
    /** Encrypted bytes sent, and to send, of the files going up now. */
    val sent: Long = 0,
    val total: Long = 0,
    /** Files that went up since the app started. */
    val uploaded: Int = 0,
    /** Why the last run stopped, when it did not finish. */
    val problem: String? = null,
    /** Files going up at the same time. */
    val active: Int = 0,
    /** Bytes a second over the last seconds. */
    val speed: Long = 0,
)

/**
 * Sends the outbox to Drive, always encrypted, as fast as the connection
 * goes.
 *
 * Every file is encrypted in the vault format ([SealedPlan]: contents, name,
 * size, date and small picture, all with keys only this vault has) while it
 * is sent: no encrypted copy is written to the phone first, so an upload
 * starts at once and needs no extra room. Only those bytes go up
 * ([EncryptedUpload] makes them), under the file's encrypted name. When Drive
 * confirms, the plain file is deleted from the phone.
 *
 * Several files go up at once (each on its own connection), new files join
 * while others are still going, small files go in a single request and large
 * ones in a single stream ([VaultTransfer]). Nothing is held back on purpose:
 * the only limits are the connection and the phone.
 *
 * A file of the same name and size already in the vault folder is not sent
 * again; another file of the same name gets " (2)" like on the phone.
 *
 * Uploads are resumable: a large file cut off by a lost connection or a
 * restart continues from what Drive received, with the same bytes.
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

    private val memory = object : TransferMemory {
        override fun session(tag: String): String? = sessions.getString(tag, null)
        override fun setSession(tag: String, url: String) {
            sessions.edit().putString(tag, url).commit()
        }
        override fun dropSession(tag: String) {
            sessions.edit().remove(tag).commit()
        }
        override fun id(tag: String): String? = sessions.getString(ID_PREFIX + tag, null)
        override fun setId(tag: String, id: String) {
            sessions.edit().putString(ID_PREFIX + tag, id).commit()
        }
        override fun head(tag: String): ByteArray? = File(tempDir, "$tag.head").takeIf { it.isFile }?.readBytes()
        override fun setHead(tag: String, head: ByteArray) {
            val temp = File(tempDir, "$tag.head.tmp")
            temp.writeBytes(head)
            temp.renameTo(File(tempDir, "$tag.head"))
        }
        override fun forget(tag: String) {
            sessions.edit().remove(tag).remove(ID_PREFIX + tag).apply()
            File(tempDir, "$tag.head").delete()
        }
    }

    private val transfer by lazy { VaultTransfer(session.api, memory) }

    private val _progress = MutableStateFlow(UploadProgress())
    val progress: StateFlow<UploadProgress> = _progress.asStateFlow()

    /** Something arrived: look at the outbox again. */
    private val pending = AtomicBoolean(false)
    /** A worker is enqueued and has not started yet. */
    private val queued = AtomicBoolean(false)
    /** Wakes a running pass when files arrive, so they join at once. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Files going up now, by path. */
    private val active = ConcurrentHashMap<String, Going>()
    private class Going(val path: String, val started: Long) {
        @Volatile var sent = 0L
        @Volatile var total = 0L
    }

    /** Encrypted bytes sent in this run (for the speed). */
    private val sentBytes = AtomicLong(0)
    private val uploadedCount = AtomicInteger(0)
    private val waitingFiles = AtomicInteger(0)
    private val waitingBytes = AtomicLong(0)
    @Volatile private var problem: String? = null

    /**
     * Names given in this pass, by Drive folder: files going up, and files
     * already up whose entry is not in the tree yet ([VaultIndex.addLater]).
     */
    private val claimed = HashMap<String, MutableMap<String, Claim>>()

    /** A name taken in a folder: the file's size, and whether it is up already. */
    private class Claim(val size: Long) {
        @Volatile var up = false
    }

    init {
        session.onKeyChanged { if (session.key() != null) kick() }
    }

    /** Asks for a pass soon, in a foreground worker that waits for the network. */
    fun kick() {
        pending.set(true)
        wake.trySend(Unit)
        if (queued.getAndSet(true)) return
        val request = OneTimeWorkRequestBuilder<VaultUploadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Counts the outbox again (a walk through it: not for every file). */
    fun refreshCounts() {
        val (files, bytes) = outbox.waiting()
        waitingFiles.set(files)
        waitingBytes.set(bytes)
        _progress.value = _progress.value.copy(waitingFiles = files, waitingBytes = bytes)
    }

    /** Run by [VaultUploadWorker]. false: try again later (network, Drive busy). */
    internal suspend fun runPasses(onProgress: suspend (UploadProgress) -> Unit): Boolean {
        queued.set(false)
        return pass.withLock {
            val wifi = wifiLock()
            try {
                val ok = withContext(Dispatchers.IO) { engine(onProgress) }
                outbox.pruneEmpty()
                ok
            } finally {
                runCatching { if (wifi?.isHeld == true) wifi.release() }
                refreshCounts()
                _progress.value = _progress.value.copy(running = false, current = null, sent = 0, total = 0, active = 0, speed = 0)
            }
        }
    }

    /** Why a pass stops early: [retry] when a later try may go through (network), not when it needs the person. */
    private class Stop(val retry: Boolean, val message: String)

    private suspend fun engine(onProgress: suspend (UploadProgress) -> Unit): Boolean = coroutineScope {
        if (session.key() == null || session.place == null) {
            problem = "保管庫が開かれていません（パスフレーズ待ち）。ファイルは端末内で待機しています。"
            publish(running = false)
            return@coroutineScope true
        }
        pending.set(false)
        wake.tryReceive()
        problem = null
        sentBytes.set(0)
        val stop = AtomicReference<Stop?>(null)
        val inFlight = ConcurrentHashMap.newKeySet<String>()
        /** Files that failed in this pass wait for the next one, not for every new file that arrives. */
        val failed = ConcurrentHashMap.newKeySet<String>()
        val finished = Channel<Boolean>(Channel.UNLIMITED)

        fun scan(): ArrayDeque<File> {
            refreshCounts()
            return ArrayDeque(outbox.ready().filter { it.absolutePath !in inFlight && it.absolutePath !in failed })
        }

        var queue = scan()
        var lastScan = System.currentTimeMillis()
        if (queue.isEmpty()) {
            publish(running = false)
            return@coroutineScope true
        }

        val ticker = launch {
            val samples = ArrayDeque<Pair<Long, Long>>()
            while (true) {
                val now = System.currentTimeMillis()
                samples.addLast(now to sentBytes.get())
                while (samples.size > SPEED_SAMPLES) samples.removeFirst()
                val (t0, b0) = samples.first()
                val speed = if (now > t0) (sentBytes.get() - b0) * 1000 / (now - t0) else 0
                onProgress(publish(running = true, speed = speed))
                delay(TICK_MS)
            }
        }

        var running = 0
        var runningBig = 0
        try {
            while (true) {
                if (stop.get() == null) {
                    val iterator = queue.iterator()
                    while (iterator.hasNext() && running < PARALLEL) {
                        val file = iterator.next()
                        val big = file.length() >= VaultTransfer.SMALL_LIMIT
                        /** Large files share the connection with small ones: some places stay for the small. */
                        if (big && runningBig >= PARALLEL_BIG) continue
                        iterator.remove()
                        if (!file.isFile || !inFlight.add(file.absolutePath)) continue
                        running++
                        if (big) runningBig++
                        launch {
                            try {
                                if (!runOne(file, stop)) failed += file.absolutePath
                            } finally {
                                inFlight.remove(file.absolutePath)
                                finished.trySend(big)
                            }
                        }
                    }
                }
                if (running == 0) {
                    if (stop.get() != null) break
                    if (queue.isEmpty()) {
                        if (!pending.getAndSet(false)) break
                        queue = scan()
                        lastScan = System.currentTimeMillis()
                        if (queue.isEmpty()) break
                    }
                    continue
                }
                select {
                    finished.onReceive { big ->
                        running--
                        if (big) runningBig--
                    }
                    wake.onReceive { }
                }
                /** New files (a download finished): into the queue, at most every few seconds. */
                if (pending.get() && stop.get() == null && (queue.isEmpty() || System.currentTimeMillis() - lastScan > RESCAN_MS)) {
                    pending.set(false)
                    queue = scan()
                    lastScan = System.currentTimeMillis()
                }
            }
        } finally {
            ticker.cancel()
            withContext(NonCancellable) {
                index.flush()
                synchronized(claimed) { claimed.clear() }
            }
        }
        val stopped = stop.get()
        if (stopped != null) problem = stopped.message
        publish(running = false)
        stopped == null || !stopped.retry
    }

    private fun publish(running: Boolean, speed: Long = 0): UploadProgress {
        val going = active.values.toList()
        val latest = going.maxByOrNull { it.started }
        val next = _progress.value.copy(
            running = running,
            waitingFiles = waitingFiles.get().coerceAtLeast(0),
            waitingBytes = waitingBytes.get().coerceAtLeast(0),
            current = latest?.path,
            sent = going.sumOf { it.sent },
            total = going.sumOf { it.total },
            uploaded = uploadedCount.get(),
            problem = problem,
            active = going.size,
            speed = speed,
        )
        _progress.value = next
        return next
    }

    /** false when [file] did not go up. */
    private suspend fun runOne(file: File, stop: AtomicReference<Stop?>): Boolean {
        try {
            uploadOne(file)
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (auth: DriveAuthException) {
            stop.compareAndSet(null, Stop(retry = false, message = "Google ドライブの許可が必要です: ${auth.message}"))
        } catch (http: DriveHttpException) {
            if (http.retryable) {
                stop.compareAndSet(null, Stop(retry = true, message = "アップロードが中断しました (${http.message})。あとで続けます。"))
            } else {
                problem = "${file.name}: ${http.message}"
            }
        } catch (error: Exception) {
            problem = "${file.name}: ${error.message ?: error.javaClass.simpleName}"
        }
        return false
    }

    /**
     * The name [wanted] gets in [parent]: itself, or with " (n)" when another
     * file has it. null when the vault (or this pass) already has this file:
     * the same name and size.
     */
    private fun claimName(parent: String, wanted: String, size: Long): String? = synchronized(claimed) {
        val known = index.tree.value?.childrenOf(parent).orEmpty().filter { !it.folder }
        if (known.any { it.size == size && sameOrNumbered(it.name, wanted) }) return null
        val mine = claimed.getOrPut(parent) { HashMap() }
        /** Only a file that is up counts as the same: one still going may yet fail. */
        if (mine.any { (taken, claim) -> claim.up && claim.size == size && sameOrNumbered(taken, wanted) }) return null
        val name = freeName(wanted, known.map { it.name }.toSet() + mine.keys)
        mine[name] = Claim(size)
        name
    }

    private fun claimDone(parent: String, name: String) = synchronized(claimed) { claimed[parent]?.get(name)?.up = true }

    private fun unclaim(parent: String, name: String) = synchronized(claimed) { claimed[parent]?.remove(name) }

    /** Thumbnails and archive checks read whole pictures: a few at a time, beside the sending. */
    private val preparing = Semaphore(PREPARE)

    private suspend fun uploadOne(file: File) {
        val key = session.key() ?: throw IllegalStateException("vault locked")
        val names = session.nameCipher() ?: throw IllegalStateException("vault locked")
        val segments = outbox.segmentsOf(file) ?: return
        val parent = index.ensureFolder(segments.dropLast(1))
        val plainSize = file.length()
        val modified = file.lastModified()
        val tag = tagOf(segments, plainSize, modified)

        val name = claimName(parent, file.name, plainSize)
        if (name == null) {
            /** Same name and size already in the vault: a repeat download. */
            memory.forget(tag)
            file.delete()
            waitingFiles.decrementAndGet()
            waitingBytes.addAndGet(-plainSize)
            return
        }
        val going = Going(segments.joinToString("/"), System.currentTimeMillis())
        active[file.absolutePath] = going
        var done = false
        try {
            val plan = transfer.prepare(tag, key, plainSize, name) {
                preparing.withPermit {
                    val thumb = Thumbs.of(context, file)
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extensionOf(name))
                    val locked = if (su.afk.kemonos.vault.extract.Unpacker.typeOf(file) != null) {
                        runCatching { su.afk.kemonos.vault.extract.Unpacker.isEncrypted(file) }.getOrNull()
                    } else null
                    SealedPlan.create(key, VaultMeta(name, plainSize, modified, mime, locked), thumb, plainSize)
                }
            }
            going.total = plan.cipherSize
            var counted = 0L
            val entry = transfer.send(
                tag = tag,
                plan = plan,
                plain = file,
                encryptedName = names.encrypt(plan.meta.name),
                parent = parent,
                properties = session.propertiesFor(folder = false, plainSize = plainSize),
                modified = modified,
            ) { at ->
                going.sent = at
                /** Only what is new counts for the speed (after a resume the position goes back). */
                if (at > counted) {
                    sentBytes.addAndGet(at - counted)
                    counted = at
                }
            }
            claimDone(parent, name)
            index.addLater(entry)
            memory.forget(tag)
            file.delete()
            done = true
            uploadedCount.incrementAndGet()
            waitingFiles.decrementAndGet()
            waitingBytes.addAndGet(-plainSize)
        } finally {
            active.remove(file.absolutePath)
            /** A file that went up keeps its name until its entry is in the tree; one that did not frees it. */
            if (!done) unclaim(parent, name)
        }
    }

    /** Temporary files of uploads that no longer have their plain file. */
    fun cleanTemp() {
        val keys = sessions.all.keys
        /** Sessions of the older way (an encrypted copy, *.pvf) cannot go on with streamed bytes: start them again. */
        val edit = sessions.edit()
        keys.filter { !it.startsWith(ID_PREFIX) && !File(tempDir, "$it.head").isFile }.forEach { edit.remove(it) }
        edit.apply()
        val live = keys.map { it.removePrefix(ID_PREFIX) }.toSet()
        tempDir.listFiles().orEmpty().forEach { file ->
            val tag = file.name.substringBefore('.')
            val stale = file.name.endsWith(".pvf") || file.name.endsWith(".tmp") ||
                (tag !in live && System.currentTimeMillis() - file.lastModified() > 60 * 60_000L)
            if (stale && active.isEmpty()) file.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun wifiLock(): WifiManager.WifiLock? = runCatching {
        /** Keeps Wi-Fi out of power saving while the screen is off, which would cut the speed. */
        context.applicationContext.getSystemService<WifiManager>()
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pfile-vault:upload")
            ?.apply {
                setReferenceCounted(false)
                acquire()
            }
    }.getOrNull()

    private fun tagOf(segments: List<String>, size: Long, modified: Long): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("${segments.joinToString("/")}|$size|$modified".toByteArray())
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val WORK_NAME = "vault-upload"
        const val CHANNEL = "vault_upload"
        const val NOTIFICATION_ID = 61_001

        /** Files going up at once. */
        const val PARALLEL = 8
        /** Of those, large ones (a stream each). */
        const val PARALLEL_BIG = 4
        private const val PREPARE = 3
        private const val TICK_MS = 500L
        private const val SPEED_SAMPLES = 6
        private const val RESCAN_MS = 3_000L
        private const val ID_PREFIX = "id:"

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
            progress.active > 1 && progress.total > 0 ->
                "${progress.active} 件を同時に送信  ${formatSize(progress.speed)}/秒  残り ${progress.waitingFiles} 件"
            progress.current != null && progress.total > 0 ->
                "${progress.current.substringAfterLast('/')}  ${progress.sent * 100 / progress.total}%  ${formatSize(progress.speed)}/秒"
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
