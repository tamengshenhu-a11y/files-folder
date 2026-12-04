package su.afk.kemonos.vault.store

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import kotlinx.coroutines.withTimeoutOrNull
import su.afk.kemonos.vault.crypto.PackPlan
import su.afk.kemonos.vault.crypto.Primitives
import su.afk.kemonos.vault.crypto.SealedPlan
import su.afk.kemonos.vault.crypto.VaultMeta
import su.afk.kemonos.vault.crypto.VaultPack
import su.afk.kemonos.vault.drive.BudgetStore
import su.afk.kemonos.vault.drive.DriveAuthException
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.drive.DriveLimitReached
import su.afk.kemonos.vault.drive.DriveLimits
import su.afk.kemonos.vault.drive.DriveRefusal
import su.afk.kemonos.vault.drive.DriveShape
import su.afk.kemonos.vault.drive.LimitKind
import su.afk.kemonos.vault.drive.PackUpload
import su.afk.kemonos.vault.drive.StorageRoom
import su.afk.kemonos.vault.drive.TransferMemory
import su.afk.kemonos.vault.drive.UploadBudget
import su.afk.kemonos.vault.drive.VaultTransfer
import su.afk.kemonos.vault.files.extensionOf
import su.afk.kemonos.vault.ui.formatSize
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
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
    /** Bytes sent to Drive in the last 24 hours, and the most the app sends in that time. */
    val dayBytes: Long = 0,
    val dayCap: Long = UploadBudget.DAILY_CAP,
    /** When the upload goes on by itself after a limit (ms since 1970), if it waits for one. */
    val resumeAt: Long? = null,
    /** Drive said "too fast" and the pace is lower for now. */
    val slowed: Boolean = false,
    /** Something Android did to the sending (a time limit, a stop), and how it goes on. */
    val notice: String? = null,
    /** When the last pass ended, and how: for the person when nothing seems to move. */
    val lastEnd: String? = null,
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
 * ones in a single stream ([VaultTransfer]).
 *
 * Small files of one folder go up together as one Drive file ([VaultPack]):
 * Drive takes only a few new files a second, so 100 small files in one pack
 * go up about as fast as one file did. Each stays a vault file of its own
 * inside (its own keys, name and small picture) and is listed, shown and
 * deleted like any other.
 *
 * Drive's limits are never reached: every request keeps the pace of
 * [DriveLimits] (new files at most 2 a second), a file starts only if it fits
 * in the day's uploads ([UploadBudget], 700 of Drive's 750 GB) and in the
 * account's storage with room to spare ([StorageRoom]), and paths keep
 * inside Drive's folder limits ([DriveShape]). When one of those is full the
 * upload stops by itself and goes on at the time it frees up.
 *
 * A file of the same name and size already in the vault folder is not sent
 * again; another file of the same name gets " (2)" like on the phone.
 *
 * Uploads are resumable: a large file cut off by a lost connection or a
 * restart continues from what Drive received, with the same bytes.
 *
 * Nothing waits for good: on Android 14 and later the sending runs as a
 * user-initiated transfer job when the app is on the screen
 * ([TransferJobs], no daily time limit); otherwise in a worker: a foreground
 * one where Android allows it ([ForegroundPermit]: on the screen, battery use
 * unrestricted, before Android 12), else a plain one that Android stops after
 * some minutes and WorkManager starts again. A request to send is never lost
 * ([kick]), a cut-off pass goes on after a few minutes (never hours), a file
 * that gets no answer for 10 minutes is tried again later instead of holding
 * the rest, and a check every 15 minutes starts the sending when files wait
 * and nothing sends ([VaultUploadCheckWorker]).
 */
@Singleton
class VaultUploader @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val session: VaultSession,
    private val index: VaultIndex,
    private val outbox: VaultOutbox,
    private val cache: VaultCache,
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

    private val budgetPrefs = context.getSharedPreferences("vault_upload_budget", Context.MODE_PRIVATE)
    private val budget = UploadBudget(object : BudgetStore {
        override fun load(): Map<Long, Long> =
            budgetPrefs.all.mapNotNull { (hour, bytes) -> hour.toLongOrNull()?.let { it to ((bytes as? Long) ?: 0L) } }.toMap()

        override fun save(hours: Map<Long, Long>) {
            budgetPrefs.edit().clear().apply { hours.forEach { (hour, bytes) -> putLong(hour.toString(), bytes) } }.apply()
        }
    })
    private val room by lazy { StorageRoom({ session.api.about() }) }
    private val transfer by lazy { VaultTransfer(session.api, memory, budget = budget, room = room) }

    /** After a limit: no pass sends anything before this time (ms since 1970); kept across restarts of the app. */
    private val state = context.getSharedPreferences("vault_upload_state", Context.MODE_PRIVATE)
    @Volatile private var blockedUntil = state.getLong(KEY_BLOCKED_UNTIL, 0L)
    @Volatile private var blockedMessage: String? = state.getString(KEY_BLOCKED_MESSAGE, null)
    /** Passes in a row that ended with Drive still saying "too fast": each waits twice as long. */
    private val busyStreak = AtomicInteger(0)

    private fun block(until: Long, message: String) {
        blockedUntil = until
        blockedMessage = message
        state.edit().putLong(KEY_BLOCKED_UNTIL, until).putString(KEY_BLOCKED_MESSAGE, message).apply()
    }

    private val _progress = MutableStateFlow(UploadProgress())
    val progress: StateFlow<UploadProgress> = _progress.asStateFlow()

    /** Something arrived: look at the outbox again. */
    private val pending = AtomicBoolean(false)
    /** Whether a kick asks for a worker: never lost for good ([KickGate]). */
    private val gate = KickGate(KICK_STALE_MS)
    /** Workers inside [VaultUploadWorker.doWork] now. */
    private val workers = AtomicInteger(0)
    /** The transfer job waits for the pass: a worker's pass starts nothing new and ends. */
    @Volatile private var handover = false
    /** Wakes a running pass when files arrive, so they join at once. */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** The person asked to send now: ends a wait after a cut-off pass. */
    private val nudge = Channel<Unit>(Channel.CONFLATED)
    /** Passes in a row cut off (network, Drive busy): each waits longer ([SendTiming.soon]). */
    private val soonStreak = AtomicInteger(0)
    /** Files Drive cannot take (too large, folder full): not tried again until the person asks. */
    private val refused = ConcurrentHashMap.newKeySet<String>()
    /** Encrypted bytes sent since the app started (for Android's view of the transfer job). */
    private val sentTotal = AtomicLong(0)
    @Volatile private var notice: String? = null
    @Volatile private var lastEnd: String? = null
    /** The last pass stopped for something only the person can do (sign in, open the vault): no pass by itself until then. */
    @Volatile private var needsPerson = false
    /** The person stopped the sending from the task manager: nothing starts by itself until they open the app or ask. */
    @Volatile private var heldByPerson = state.getBoolean(KEY_HELD_BY_PERSON, false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
        /** The vault was opened (the person typed the passphrase): what waits goes now. */
        session.onKeyChanged { if (session.key() != null) kick(force = true) }
    }

    /**
     * Asks for a pass soon: a running pass takes the new files at once; else
     * the transfer job (Android 14+, the app on the screen) or a foreground
     * worker that waits for the network. [force]: the person asked (or the
     * app came on the screen), so a wait after a cut-off pass ends too and a
     * worker is asked for even if one was asked for a moment ago.
     */
    fun kick(force: Boolean = false) {
        pending.set(true)
        wake.trySend(Unit)
        if (force) nudge.trySend(Unit)
        /** Stopped by the person: the files wait until they open the app or ask ([appShown], [sendNow]). */
        if (heldByPerson) return
        if (TransferJobs.offer(context, waitingBytes.get(), force)) return
        /**
         * A worker runs (its pass takes the files), or one was asked for
         * moments ago and has not started yet: nothing more. Else a new
         * request replaces any that waits (one Android holds back, or one
         * that never started), so it runs now.
         */
        if (gate.ask(System.currentTimeMillis(), force, workers.get()) == KickGate.Ask.NONE) return
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, workRequest())
    }

    /** A request for a worker now (the network permitting). */
    private fun workRequest() = OneTimeWorkRequestBuilder<VaultUploadWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .apply {
            /**
             * Expedited: it starts at once. Before Android 12 WorkManager runs
             * expedited work in a foreground service by itself, so not when
             * Android refused one: the worker then runs plain.
             */
            if (Build.VERSION.SDK_INT >= ForegroundRule.BACKGROUND_LIMIT_SDK || ForegroundPermit.mayStart(context)) {
                setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
        }
        .build()

    /**
     * Android refused a worker its foreground service: that worker ends at
     * once (WorkManager would keep it as foreground without the service, out
     * of Android's reach) and this one runs plain in its place.
     */
    internal fun runAgainPlain() {
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, workRequest())
    }

    /** "今すぐ送信": files Drive refused before are tried again too, and a stop by the person ends. */
    fun sendNow() {
        refused.clear()
        soonStreak.set(0)
        release()
        kick(force = true)
    }

    /** The person's stop ([stoppedBySystem]) ends: they opened the app or asked to send. */
    private fun release() {
        if (!heldByPerson) return
        heldByPerson = false
        state.edit().putBoolean(KEY_HELD_BY_PERSON, false).apply()
    }

    /** After the person allowed Google again (or the vault was looked for): a pass stopped for them goes now. */
    fun personActed() {
        if (needsPerson) kick(force = true)
    }

    /**
     * The app came on the screen: Android allows a long transfer again (and
     * resets the 6 hours of a foreground service), so what waits goes now.
     */
    fun appShown() {
        ForegroundPermit.shown(context)
        release()
        if (notice != null) {
            notice = null
            _progress.value = _progress.value.copy(notice = null)
        }
        context.getSystemService<NotificationManager>()?.cancel(NOTIFICATION_PAUSED)
        scope.launch {
            refreshCounts()
            if (waitingFiles.get() > 0 && session.key() != null && blockedAt() == null) kick(force = true)
        }
    }

    /**
     * The check every 15 minutes: files wait, nothing sends and no limit
     * holds them back, so a pass is started (whatever was lost before).
     */
    internal suspend fun check() = withContext(Dispatchers.IO) {
        refreshCounts()
        if (waitingFiles.get() == 0 || session.key() == null || needsPerson || heldByPerson) return@withContext
        blockedAt()?.let { until ->
            scheduleAt(until)
            return@withContext
        }
        if (pass.isLocked || TransferJobs.active) return@withContext
        if (outbox.ready().none { it.absolutePath !in refused }) return@withContext
        kick(force = true)
    }

    /** Counts the outbox again (a walk through it: not for every file). */
    fun refreshCounts() {
        val (files, bytes) = outbox.waiting()
        waitingFiles.set(files)
        waitingBytes.set(bytes)
        _progress.value = _progress.value.copy(waitingFiles = files, waitingBytes = bytes)
    }

    /** How a pass ended. */
    internal sealed interface PassEnd {
        /** Done, or stopped for something only the person can fix. */
        data object Done : PassEnd

        /** Cut off (network, Drive busy): goes on by itself in a few minutes ([retryDelay]). */
        data object Soon : PassEnd

        /** A limit is full: go on at [time]. */
        data class At(val time: Long) : PassEnd

        /** Another runner (the transfer job or a worker) is sending: it takes the new files. */
        data object Elsewhere : PassEnd
    }

    /**
     * Run by [VaultUploadWorker] and by the transfer job. Files that come
     * while a pass ends go in another pass at once. [byJob]: the job waits
     * for a worker's pass, which ends early for it ([handover]); a worker
     * finding another pass running leaves it to that one.
     */
    internal suspend fun runPasses(byJob: Boolean, onProgress: suspend (UploadProgress) -> Unit): PassEnd {
        while (true) {
            if (!pass.tryLock()) {
                if (!byJob) return PassEnd.Elsewhere
                /** The worker's pass starts nothing new and ends; never left on if the job stops meanwhile. */
                pass.lockWhile { waiting ->
                    handover = waiting
                    if (waiting) wake.trySend(Unit)
                }
            }
            val end = try {
                val wifi = wifiLock()
                try {
                    val end = withContext(Dispatchers.IO) { engine(onProgress) }
                    outbox.pruneEmpty()
                    end
                } finally {
                    runCatching { if (wifi?.isHeld == true) wifi.release() }
                    refreshCounts()
                    _progress.value = _progress.value.copy(running = false, current = null, sent = 0, total = 0, active = 0, speed = 0, dayBytes = budget.used())
                }
            } finally {
                pass.unlock()
            }
            /** Files that came while it ended (after its last look) go now, not at the next kick. */
            if (!SendTiming.passAgain(end == PassEnd.Done, needsPerson, !byJob && handover, pending.get())) return end
        }
    }

    /**
     * After a pass: when the next one should run by itself (ms since 1970),
     * or null when none is needed (nothing waits, or the job goes on).
     */
    internal suspend fun nextRunAfter(end: PassEnd, byJob: Boolean = false): Long? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val at = when (end) {
            PassEnd.Elsewhere -> null
            PassEnd.Soon -> now + retryDelay()
            is PassEnd.At -> end.time
            PassEnd.Done -> when {
                (!byJob && TransferJobs.active) || waitingFiles.get() == 0 || needsPerson || heldByPerson -> null
                /** Files that failed in this pass (or wait for a download to finish): tried again in a few minutes. */
                outbox.ready().any { it.absolutePath !in refused } -> now + FOLLOW_UP_MS
                else -> null
            }
        }
        if (at != null) noteEnd("${clock(at)} に続きを送ります")
        at
    }

    /** The wait after a cut-off pass: 1, 2, 4, 8, then 10 minutes (never WorkManager's hours). */
    internal fun retryDelay(): Long = SendTiming.soon(soonStreak.getAndIncrement())

    /** Waits [ms], or less when the person asks to send now. */
    internal suspend fun waitOrNudge(ms: Long) {
        nudge.tryReceive()
        withTimeoutOrNull(ms) { nudge.receive() }
    }

    /** Waits until files arrive (a kick) or [ms] pass. */
    internal suspend fun awaitFiles(ms: Long) {
        if (pending.get()) return
        withTimeoutOrNull(ms) { wake.receive() }
    }

    /** Something waits to be looked at (a kick since the last pass looked). */
    internal fun hasPending(): Boolean = pending.get()

    /** The last pass stopped for something only the person can do: no pass by itself until they act. */
    internal fun waitsForPerson(): Boolean = needsPerson

    /** The person stopped the sending from the task manager. */
    internal fun heldByPerson(): Boolean = heldByPerson

    /** A pass runs now (the transfer job's or a worker's). */
    internal fun passRunning(): Boolean = pass.isLocked

    /** Encrypted bytes sent since the app started. */
    internal fun sentSinceStart(): Long = sentTotal.get()

    /** When a limit keeps every upload waiting: until then (ms since 1970); null when none does. */
    internal fun blockedAt(): Long? = blockedUntil.takeIf { it > System.currentTimeMillis() }

    /** A worker started: the next [kick] after it ends asks for one again. */
    internal fun workerStarted() {
        workers.incrementAndGet()
        gate.started()
    }

    /**
     * A worker ended. Kicks while it ran asked for nothing ([KickGate]):
     * when the last one ends and files came at its very end (after its pass
     * looked), a new pass is asked for. [askAgain] is false when it set a
     * run for later (a cut, a limit) or Android stopped it (WorkManager runs
     * it again).
     */
    internal fun workerEnded(askAgain: Boolean) {
        if (workers.decrementAndGet() == 0 && askAgain) askIfWaiting()
    }

    /**
     * The transfer job ended: a kick that came at its very end (after its
     * last look) goes to a worker.
     */
    internal fun jobEnded() {
        askIfWaiting()
    }

    private fun askIfWaiting() {
        if (pending.get() && !needsPerson && !heldByPerson && blockedAt() == null) kick()
    }

    private fun noteEnd(text: String) {
        lastEnd = "${clock(System.currentTimeMillis())} $text"
        _progress.value = _progress.value.copy(lastEnd = lastEnd)
    }

    /**
     * Android stopped a worker or the job ([reason]: WorkManager's or
     * JobScheduler's stop reason, the same numbers). Kept for the screen; a
     * stop that only the app being opened ends is told in a notification.
     */
    internal fun stoppedBySystem(reason: Int, byJob: Boolean) {
        if (reason == WorkInfo.STOP_REASON_CANCELLED_BY_APP || reason == WorkInfo.STOP_REASON_NOT_STOPPED) return
        noteEnd("Android が止めました（${stopReasonText(reason, byJob)}）")
        val told = when (reason) {
            WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> {
                /** No foreground service until the app is opened: the workers run plain meanwhile. */
                ForegroundPermit.refused(context)
                "Android の制限（閉じている間の通知付きの送信は 1 日 6 時間まで）に達しました。閉じている間は少しずつ送り、アプリを開くとまとめて送ります" +
                    if (TransferJobs.supported()) "（開いている間に始めた送信には、この時間制限がありません）。" else "。"
            }
            WorkInfo.STOP_REASON_USER -> {
                heldByPerson = true
                state.edit().putBoolean(KEY_HELD_BY_PERSON, true).apply()
                "送信がタスク マネージャーから止められました。「今すぐ送信」を押すか、次にアプリを開いたときに再開します。"
            }
            else -> null
        } ?: return
        notice = told
        _progress.value = _progress.value.copy(notice = told)
        if (reason == WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT) showPaused(told)
    }

    /** A plain notification (no service needed): tapping it opens the app, and the sending goes on at full pace. */
    private fun showPaused(text: String) {
        runCatching {
            ensureChannel(context)
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                PendingIntent.getActivity(context, NOTIFICATION_PAUSED, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("閉じている間は少しずつ送信しています")
                .setContentText("タップするとアプリが開き、まとめて送ります")
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .apply { if (open != null) setContentIntent(open) }
                .build()
            context.getSystemService<NotificationManager>()?.notify(NOTIFICATION_PAUSED, notification)
        }
    }

    /** A run at [time] (the network permitting): after a limit, a cut, or for files left over. */
    internal fun scheduleAt(time: Long) {
        val wait = (time - System.currentTimeMillis()).coerceAtLeast(MIN_LATER_MS)
        val request = OneTimeWorkRequestBuilder<VaultUploadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(wait, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_LATER, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Why a pass stops early: [retry] when a later try may go through
     * (network), not when it needs the person; [until] when a limit says when.
     */
    private class Stop(val retry: Boolean, val message: String, val until: Long? = null)

    private suspend fun engine(onProgress: suspend (UploadProgress) -> Unit): PassEnd = coroutineScope {
        if (session.key() == null || session.place == null) {
            problem = "保管庫が開かれていません（パスフレーズ待ち）。ファイルは端末内で待機しています。"
            needsPerson = true
            /** Looked at: nothing goes before the vault is opened, which asks again ([VaultSession.onKeyChanged]). */
            pending.set(false)
            wake.tryReceive()
            publish(running = false)
            noteEnd("保管庫が開かれていないため送れません")
            return@coroutineScope PassEnd.Done
        }
        val blocked = blockedUntil
        if (System.currentTimeMillis() < blocked) {
            /** A limit is still full: nothing is sent, not even a question to Drive. */
            problem = blockedMessage
            publish(running = false)
            return@coroutineScope PassEnd.At(blocked)
        }
        blockedMessage = null
        needsPerson = false
        pending.set(false)
        wake.tryReceive()
        problem = null
        sentBytes.set(0)
        val stop = AtomicReference<Stop?>(null)
        val inFlight = ConcurrentHashMap.newKeySet<String>()
        /** Files that failed in this pass wait for the next one, not for every new file that arrives. */
        val failed = ConcurrentHashMap.newKeySet<String>()
        val finished = Channel<Lane>(Channel.UNLIMITED)

        /** Packs of an earlier run whose answer never came: on Drive or not? */
        failed += recoverPacks()

        fun scan(): ArrayDeque<File> {
            refreshCounts()
            return ArrayDeque(
                outbox.ready().filter { it.absolutePath !in inFlight && it.absolutePath !in failed && it.absolutePath !in refused },
            )
        }

        var queue = scan()
        var lastScan = System.currentTimeMillis()
        if (queue.isEmpty()) {
            publish(running = false)
            noteEnd(if (waitingFiles.get() == 0) "送信待ちはありません" else "送れるファイルはありません（ダウンロード・展開の途中か、送れないファイル）")
            return@coroutineScope PassEnd.Done
        }

        /** Files (or packs) going up, each watched: one with no answer for [UNIT_STALL_MS] stops and goes again later. */
        val watches = ConcurrentHashMap<Job, Watch>()

        val ticker = launch {
            val samples = ArrayDeque<Pair<Long, Long>>()
            while (true) {
                val now = System.currentTimeMillis()
                samples.addLast(now to sentBytes.get())
                while (samples.size > SPEED_SAMPLES) samples.removeFirst()
                val (t0, b0) = samples.first()
                val speed = if (now > t0) (sentBytes.get() - b0) * 1000 / (now - t0) else 0
                watches.forEach { (job, watch) ->
                    if (!watch.stalled && now - watch.at > UNIT_STALL_MS) {
                        watch.stalled = true
                        problem = "${watch.label}: 応答がないため、あとで送り直します"
                        job.cancel()
                    }
                }
                onProgress(publish(running = true, speed = speed))
                delay(TICK_MS)
            }
        }

        var running = 0
        var runningBig = 0
        var runningSmall = 0
        try {
            while (true) {
                if (stop.get() == null && !handover) {
                    var at = 0
                    while (at < queue.size && running < PARALLEL) {
                        val file = queue[at]
                        val big = file.length() >= VaultTransfer.SMALL_LIMIT
                        /**
                         * Large files share the connection with small ones: some
                         * places stay for the small. Small ones wait while a few
                         * go: Drive takes new files only so fast, and those that
                         * gather meanwhile go up together in one pack.
                         */
                        if (if (big) runningBig >= PARALLEL_BIG else runningSmall >= PARALLEL_SMALL) {
                            at++
                            continue
                        }
                        queue.removeAt(at)
                        if (!file.isFile || !inFlight.add(file.absolutePath)) continue
                        val group = if (big) listOf(file) else listOf(file) + gather(queue, file, inFlight)
                        val lane = if (big) Lane.BIG else Lane.SMALL
                        running++
                        if (big) runningBig++ else runningSmall++
                        val label = if (group.size == 1) file.name else "${file.name} ほか ${group.size - 1} 件"
                        val watch = Watch(label)
                        val unit = launch(start = CoroutineStart.LAZY) {
                            try {
                                if (group.size == 1) {
                                    when (runOne(file, stop, watch)) {
                                        Outcome.UP -> Unit
                                        Outcome.FAILED -> failed += file.absolutePath
                                        Outcome.REFUSED -> refused += file.absolutePath
                                    }
                                } else {
                                    val (left, outcome) = runPack(group, stop, watch)
                                    if (outcome == Outcome.REFUSED) refused += left else failed += left
                                }
                            } finally {
                                /** No answer for too long: what did not go up waits for the next pass. */
                                if (watch.stalled) group.forEach { if (it.isFile) failed += it.absolutePath }
                                group.forEach { inFlight.remove(it.absolutePath) }
                                finished.trySend(lane)
                            }
                        }
                        watches[unit] = watch
                        unit.invokeOnCompletion { watches.remove(unit) }
                        unit.start()
                    }
                }
                if (running == 0) {
                    if (stop.get() != null || handover) break
                    if (queue.isEmpty()) {
                        if (!pending.getAndSet(false)) break
                        queue = scan()
                        lastScan = System.currentTimeMillis()
                        if (queue.isEmpty()) break
                    }
                    continue
                }
                select {
                    finished.onReceive { lane ->
                        running--
                        if (lane == Lane.BIG) runningBig-- else runningSmall--
                    }
                    wake.onReceive { }
                }
                /** New files (a download finished): into the queue, at most every few seconds. */
                if (pending.get() && stop.get() == null && !handover && (queue.isEmpty() || System.currentTimeMillis() - lastScan > RESCAN_MS)) {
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
        if (stopped?.until != null) block(stopped.until, stopped.message)
        needsPerson = stopped != null && !stopped.retry
        publish(running = false)
        when {
            stopped == null -> noteEnd(
                when {
                    handover -> "送信をジョブへ引き継ぎました"
                    failed.isEmpty() && refused.isEmpty() -> "送信待ちを送り終えました"
                    else -> "送信を終えました（送れなかったもの ${failed.size + refused.size} 件）"
                },
            )
            else -> noteEnd("止まりました: ${stopped.message}")
        }
        when {
            stopped == null || !stopped.retry -> PassEnd.Done
            stopped.until != null -> PassEnd.At(stopped.until)
            else -> PassEnd.Soon
        }
    }

    /** One file (or pack) going up: when it last moved, so one that hangs is stopped. */
    private class Watch(val label: String) {
        @Volatile var at = System.currentTimeMillis()
        @Volatile var stalled = false
        fun touch() {
            at = System.currentTimeMillis()
        }
    }

    /** How one file (or pack) went. */
    private enum class Outcome { UP, FAILED, REFUSED }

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
            dayBytes = budget.used(),
            dayCap = budget.cap,
            resumeAt = blockedUntil.takeIf { it > System.currentTimeMillis() },
            slowed = session.api.limits.speed() < 1.0,
            notice = notice,
            lastEnd = lastEnd,
        )
        _progress.value = next
        return next
    }

    private enum class Lane { BIG, SMALL }

    /**
     * Small files of [first]'s folder still in [queue], taken out of it: they
     * go up with [first] in one pack (or a few, [PackPlan.build]).
     */
    private fun gather(queue: ArrayDeque<File>, first: File, inFlight: MutableSet<String>): List<File> {
        val folder = first.parentFile ?: return emptyList()
        var bytes = first.length()
        val taken = ArrayList<File>()
        for (file in queue) {
            if (taken.size + 1 >= VaultPack.MAX_MEMBERS || bytes >= PACK_BYTES) break
            if (file.parentFile != folder) continue
            val size = file.length()
            if (size >= VaultTransfer.SMALL_LIMIT || bytes + size > PACK_BYTES || !file.isFile) continue
            if (!inFlight.add(file.absolutePath)) continue
            taken += file
            bytes += size
        }
        if (taken.isNotEmpty()) {
            val gone = taken.toHashSet()
            queue.removeAll { it in gone }
        }
        return taken
    }

    private suspend fun runOne(file: File, stop: AtomicReference<Stop?>, watch: Watch): Outcome =
        guarded(watch.label, stop) { uploadOne(file, watch) }

    /** Paths of [files] that did not go up, and why. */
    private suspend fun runPack(files: List<File>, stop: AtomicReference<Stop?>, watch: Watch): Pair<List<String>, Outcome> {
        val left = files.map { it.absolutePath }.toMutableSet()
        val outcome = guarded(watch.label, stop) { uploadPack(files, watch) { left -= it.absolutePath } }
        return left.filter { File(it).isFile } to outcome
    }

    /** Runs [block]; how it went, with the reason of a failure in [problem] or [stop]. */
    private suspend fun guarded(label: String, stop: AtomicReference<Stop?>, block: suspend () -> Unit): Outcome {
        try {
            block()
            return Outcome.UP
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (auth: DriveAuthException) {
            stop.compareAndSet(null, Stop(retry = false, message = "Google ドライブの許可が必要です: ${auth.message}"))
        } catch (limit: DriveLimitReached) {
            stop.compareAndSet(null, Stop(retry = true, message = waitMessage(limit.kind, limit.until), until = limit.until))
        } catch (refused: DriveRefusal) {
            problem = "$label: ${refusalMessage(refused)}"
            return Outcome.REFUSED
        } catch (http: DriveHttpException) {
            val now = System.currentTimeMillis()
            when {
                http.dailyLimit -> DriveLimits.nextPacificMidnight(now).let {
                    stop.compareAndSet(null, Stop(retry = true, message = waitMessage(LimitKind.API_DAILY, it), until = it))
                }
                http.storageFull -> {
                    room.forget()
                    val until = now + StorageRoom.RETRY_MS
                    stop.compareAndSet(null, Stop(retry = true, message = waitMessage(LimitKind.STORAGE, until), until = until))
                }
                http.rateLimited -> {
                    /**
                     * "Too fast" for a minute and a half even at a slower pace:
                     * another app busy on the account, or its 750 GB a day
                     * spent elsewhere. 15 minutes, then 30, 60, 120.
                     */
                    val until = now + (BUSY_WAIT_MS shl busyStreak.getAndIncrement().coerceAtMost(3))
                    stop.compareAndSet(null, Stop(retry = true, message = waitMessage(LimitKind.BUSY, until), until = until))
                }
                http.shapeLimit -> {
                    problem = "$label: Google ドライブのフォルダの上限（1 フォルダ 50 万件・100 階層）に当たるため送れません"
                    return Outcome.REFUSED
                }
                http.retryable -> stop.compareAndSet(null, Stop(retry = true, message = "アップロードが中断しました (${http.message})。数分後に続けます。"))
                else -> problem = "$label: ${http.message}"
            }
        } catch (error: Exception) {
            problem = "$label: ${error.message ?: error.javaClass.simpleName}"
        }
        return Outcome.FAILED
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
    private val preparingHot = Semaphore(1)

    private suspend fun uploadOne(file: File, watch: Watch) {
        val key = session.key() ?: throw IllegalStateException("vault locked")
        val names = session.nameCipher() ?: throw IllegalStateException("vault locked")
        /** Deeper than Drive's 100 levels: the deepest folders become one. */
        val segments = outbox.segmentsOf(file)?.let { DriveShape.fitDepth(it) } ?: return
        val parent = index.ensureFolder(segments.dropLast(1))
        watch.touch()
        val inFolder = (index.tree.value?.countIn(parent) ?: 0) + synchronized(claimed) { claimed[parent]?.count { !it.value.up } ?: 0 }
        if (inFolder >= DriveShape.FOLDER_ITEMS) throw DriveRefusal("folder full")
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
            val plan = transfer.prepare(tag, key, plainSize, name) { planFor(file, name, plainSize, modified) }
            watch.touch()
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
                watch.touch()
                /** Only what is new counts for the speed (after a resume the position goes back). */
                if (at > counted) {
                    sentBytes.addAndGet(at - counted)
                    sentTotal.addAndGet(at - counted)
                    counted = at
                }
            }
            claimDone(parent, name)
            busyStreak.set(0)
            soonStreak.set(0)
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

    /** A new plan for [file]: its small picture, type and whether it is a locked archive, sealed with it. */
    private suspend fun planFor(file: File, name: String, plainSize: Long, modified: Long): SealedPlan {
        val key = session.key() ?: throw IllegalStateException("vault locked")
        return preparing.withPermit {
            /** A warm phone (a game, say) gets one picture made at a time, not [PREPARE]. */
            val gate = if (DeviceLoad.hot(context)) preparingHot else null
            gate?.acquire()
            try {
                /** Thumbs decodes at background priority itself. */
                val thumb = Thumbs.of(context, file)
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extensionOf(name))
                val locked = if (su.afk.kemonos.vault.extract.Unpacker.typeOf(file) != null) {
                    runCatching { su.afk.kemonos.vault.extract.Unpacker.isEncrypted(file) }.getOrNull()
                } else null
                SealedPlan.create(key, VaultMeta(name, plainSize, modified, mime, locked), thumb, plainSize)
            } finally {
                gate?.release()
            }
        }
    }

    /** A small file of a pack, with the name it gets in the vault. */
    private class Member(val file: File, val name: String, val tag: String, val size: Long, val modified: Long)

    /**
     * [files] (small, one folder) up in packs: as many as fit in one
     * ([PackPlan.build]), one Drive file each. [up] hears of each file that
     * went up (or was there already).
     */
    private suspend fun uploadPack(files: List<File>, watch: Watch, up: (File) -> Unit) = coroutineScope {
        val key = session.key() ?: throw IllegalStateException("vault locked")
        val names = session.nameCipher() ?: throw IllegalStateException("vault locked")
        val folder = outbox.segmentsOf(files.first())?.let { DriveShape.fitDepth(it) }?.dropLast(1) ?: return@coroutineScope
        val parent = index.ensureFolder(folder)
        watch.touch()
        val inFolder = (index.tree.value?.countIn(parent) ?: 0) + synchronized(claimed) { claimed[parent]?.count { !it.value.up } ?: 0 }
        if (inFolder + files.size > DriveShape.FOLDER_ITEMS) throw DriveRefusal("folder full")

        val members = ArrayList<Member>()
        for (file in files) {
            val segments = outbox.segmentsOf(file)?.let { DriveShape.fitDepth(it) } ?: continue
            val size = file.length()
            val modified = file.lastModified()
            val tag = tagOf(segments, size, modified)
            val name = claimName(parent, file.name, size)
            if (name == null) {
                /** Same name and size already in the vault: a repeat download. */
                memory.forget(tag)
                file.delete()
                up(file)
                waitingFiles.decrementAndGet()
                waitingBytes.addAndGet(-size)
                continue
            }
            members += Member(file, name, tag, size, modified)
        }
        if (members.isEmpty()) return@coroutineScope

        val path = (folder + members.first().name).joinToString("/") + if (members.size > 1) " ほか ${members.size - 1} 件" else ""
        val going = Going(path, System.currentTimeMillis())
        val goingKey = "pack:" + members.first().file.absolutePath
        active[goingKey] = going
        val done = HashSet<Member>()
        try {
            /** Small pictures of all of them at once (a few at a time: [preparing]). */
            val plans = members.map { m -> async { planFor(m.file, m.name, m.size, m.modified).also { watch.touch() } } }.awaitAll()
            var rest = members.zip(plans)
            going.total = plans.sumOf { it.cipherSize }
            var before = 0L
            while (rest.isNotEmpty()) {
                if (rest.size == 1) {
                    val (m, fresh) = rest.single()
                    val plan = transfer.prepare(m.tag, key, m.size, m.name) { fresh }
                    var counted = 0L
                    val entry = transfer.send(
                        tag = m.tag, plan = plan, plain = m.file, encryptedName = names.encrypt(plan.meta.name), parent = parent,
                        properties = session.propertiesFor(folder = false, plainSize = m.size), modified = m.modified,
                    ) { at ->
                        going.sent = before + at
                        watch.touch()
                        if (at > counted) {
                            sentBytes.addAndGet(at - counted)
                            sentTotal.addAndGet(at - counted)
                            counted = at
                        }
                    }
                    finish(listOf(m), parent, done, up)
                    memory.forget(m.tag)
                    index.addLater(entry)
                    break
                }
                val pack = PackPlan.build(key, rest.map { it.second to it.first.file }, maxBytes = PACK_BYTES + VaultTransfer.SMALL_LIMIT)
                val taken = rest.take(pack.plans.size).map { it.first }
                rest = rest.drop(pack.plans.size)
                val id = transfer.newId()
                /** Kept until the pack is in the vault: after a crash, [recoverPacks] looks whether it went up. */
                if (id != null) sessions.edit().putString(PACK_PREFIX + id, taken.joinToString("\n") { "${it.file.absolutePath}\t${it.size}\t${it.modified}" }).commit()
                var counted = 0L
                val entry = transfer.sendPack(
                    id = id,
                    upload = PackUpload.of(pack),
                    encryptedName = PACK_NAME_PREFIX + Primitives.toB64Url(Primitives.randomBytes(12)),
                    parent = parent,
                    properties = session.propertiesForPack(pack.sealedDirectory),
                    modified = null,
                ) { at ->
                    going.sent = before + at
                    watch.touch()
                    if (at > counted) {
                        sentBytes.addAndGet(at - counted)
                        sentTotal.addAndGet(at - counted)
                        counted = at
                    }
                }
                before += pack.length
                watch.touch()
                cache.putHeads(entry.id, pack.heads)
                index.addLater(entry)
                taken.forEach { memory.forget(it.tag) }
                finish(taken, parent, done, up)
                if (id != null) sessions.edit().remove(PACK_PREFIX + id).apply()
            }
            busyStreak.set(0)
            soonStreak.set(0)
        } finally {
            active.remove(goingKey)
            members.forEach { if (it !in done) unclaim(parent, it.name) }
        }
    }

    /** [went] are in the vault: their plain files go, the counts follow. */
    private fun finish(went: List<Member>, parent: String, done: MutableSet<Member>, up: (File) -> Unit) {
        went.forEach { m ->
            claimDone(parent, m.name)
            m.file.delete()
            done += m
            up(m.file)
            uploadedCount.incrementAndGet()
            waitingFiles.decrementAndGet()
            waitingBytes.addAndGet(-m.size)
        }
    }

    /**
     * Packs sent before whose answer never came (the app was closed): one
     * that is on Drive goes into the vault and its files leave the phone;
     * one that is not is forgotten and its files go again. Paths of files
     * whose pack could not be looked at now (they wait for the next pass).
     */
    private suspend fun recoverPacks(): Set<String> {
        val waiting = HashSet<String>()
        sessions.all.filterKeys { it.startsWith(PACK_PREFIX) }.forEach { (key, value) ->
            val id = key.removePrefix(PACK_PREFIX)
            val members = (value as? String).orEmpty().lines().mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size != 3) null else Triple(File(parts[0]), parts[1].toLongOrNull() ?: -1, parts[2].toLongOrNull() ?: -1)
            }
            val found = try {
                session.api.existing(id)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                waiting += members.map { it.first.absolutePath }
                return@forEach
            }
            if (found != null) {
                index.add(found)
                members.forEach { (file, size, modified) ->
                    if (file.isFile && file.length() == size && file.lastModified() == modified) {
                        file.delete()
                        uploadedCount.incrementAndGet()
                    }
                }
            }
            sessions.edit().remove(key).apply()
        }
        return waiting
    }

    /** Temporary files of uploads that no longer have their plain file. */
    fun cleanTemp() {
        val keys = sessions.all.keys.filter { !it.startsWith(PACK_PREFIX) }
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

        const val WORK_LATER = "vault-upload-later"
        const val WORK_CHECK = "vault-upload-check"
        /** "Sending paused": Android stopped it and only the app being opened goes on. */
        const val NOTIFICATION_PAUSED = 61_003

        /** A worker asked for that has not started by then is asked for again. */
        private const val KICK_STALE_MS = 60_000L
        /** Files that failed in a pass go again after this. */
        private const val FOLLOW_UP_MS = 5 * 60_000L
        /** A file (or pack) with no answer and no byte sent for this long is stopped and goes in a later pass. */
        private const val UNIT_STALL_MS = 10 * 60_000L
        private const val CHECK_MINUTES = 15L

        /** The check every 15 minutes, kept once ([ExistingPeriodicWorkPolicy.KEEP]). */
        fun ensureCheck(context: Context) {
            val request = PeriodicWorkRequestBuilder<VaultUploadCheckWorker>(CHECK_MINUTES, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_CHECK, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** Android's stop reasons (WorkManager's and JobScheduler's are the same numbers), for the screen. */
        fun stopReasonText(reason: Int, byJob: Boolean): String = when (reason) {
            WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT -> "バックグラウンドの送信時間（1 日 6 時間）の上限"
            WorkInfo.STOP_REASON_USER -> "タスク マネージャーから停止"
            WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> "ネットワークが切れた"
            WorkInfo.STOP_REASON_TIMEOUT -> "実行時間の上限"
            WorkInfo.STOP_REASON_QUOTA -> "バックグラウンド実行の割り当てを使い切った"
            WorkInfo.STOP_REASON_APP_STANDBY -> "アプリ待機バケット"
            WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION -> "バックグラウンド制限（電池の設定）"
            WorkInfo.STOP_REASON_DEVICE_STATE -> "端末の状態（省電力など）"
            WorkInfo.STOP_REASON_SYSTEM_PROCESSING -> "システムの都合"
            WorkInfo.STOP_REASON_PREEMPT -> "ほかの処理に交代"
            else -> "理由 $reason"
        } + if (byJob) "・ジョブ" else "・ワーカー"

        /** Files (or packs) going up at once (new files still start at most 2 a second: [DriveLimits]). */
        const val PARALLEL = 8
        /** Of those, large ones (a stream each). */
        const val PARALLEL_BIG = 4
        /** Of those, small files or packs of them: the rest gather meanwhile into the next packs. */
        const val PARALLEL_SMALL = 4
        /** Plain bytes a pack gathers at most (it may hold up to [VaultPack.MAX_MEMBERS] files). */
        const val PACK_BYTES = 48L * 1024 * 1024
        private const val PACK_PREFIX = "pack:"
        /** Drive name of a pack: no name of a file of the vault starts so ([su.afk.kemonos.vault.crypto.NameCipher]). */
        private const val PACK_NAME_PREFIX = "pvp."
        /** Small pictures made at once (a pack makes many). */
        private val PREPARE = Runtime.getRuntime().availableProcessors().coerceIn(3, 6)
        private const val TICK_MS = 500L
        private const val SPEED_SAMPLES = 6
        private const val RESCAN_MS = 3_000L
        private const val ID_PREFIX = "id:"
        /** "Too fast" even at a slow pace: wait this long before trying again. */
        private const val BUSY_WAIT_MS = 15 * 60_000L
        private const val MIN_LATER_MS = 60_000L
        private const val KEY_BLOCKED_UNTIL = "blocked_until"
        private const val KEY_BLOCKED_MESSAGE = "blocked_message"
        private const val KEY_HELD_BY_PERSON = "held_by_person"

        private fun clock(time: Long): String = SimpleDateFormat("M/d HH:mm", Locale.JAPAN).format(Date(time))

        /** What the person reads while the upload waits for [kind] until [until]. */
        fun waitMessage(kind: LimitKind, until: Long): String = when (kind) {
            LimitKind.DAILY_UPLOAD ->
                "24 時間の送信量が ${su.afk.kemonos.vault.ui.formatDecimalGb(UploadBudget.DAILY_CAP)} に達しました（Google ドライブの 1 日 750 GB の上限に触れないための区切り）。${clock(until)} から続きを送ります。"
            LimitKind.STORAGE ->
                "Google ドライブの空きが足りません（メールなどのための余裕を残して止めています）。空きを作ると ${clock(until)} ごろ自動で再開します。"
            LimitKind.API_DAILY ->
                "Google ドライブの 1 日のリクエスト上限に達しました。${clock(until)}（太平洋時間の 0 時）から続けます。"
            LimitKind.DAILY_DOWNLOAD ->
                "Google ドライブの 1 日のダウンロード量の上限が近いため止めています。${clock(until)} から続けます。"
            LimitKind.BUSY ->
                "Google ドライブが混み合っているため（同じアカウントの他のアプリなど）、${clock(until)} まで待ってからゆっくり再開します。"
        }

        private fun refusalMessage(refused: DriveRefusal): String = when (refused.message) {
            "folder full" -> "このフォルダは Google ドライブの上限（50 万件）に近いため送れません"
            "one file is larger than a day's uploads" -> "1 日に送れる量（${su.afk.kemonos.vault.ui.formatDecimalGb(UploadBudget.DAILY_CAP)}）より大きいファイルは送れません"
            else -> "Google ドライブが 1 ファイルで受け付ける大きさを超えています"
        }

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
        uploader.workerStarted()
        /** Whether files that came at its very end get a new pass when it ends ([VaultUploader.workerEnded]). */
        var askAgain = false
        try {
            /**
             * The transfer job, or another worker, sends now: its pass takes
             * the files and looks once more before it ends. No foreground
             * service for nothing.
             */
            if (TransferJobs.active || uploader.passRunning()) {
                askAgain = true
                return Result.success()
            }
            /** The person stopped the sending: it waits for them ([VaultUploader.sendNow], the app opened). */
            if (uploader.heldByPerson()) return Result.success()
            uploader.blockedAt()?.let { until ->
                /** A limit is full: no notification, nothing sent; a run is set for when it frees up. */
                uploader.scheduleAt(until)
                return Result.success()
            }
            /**
             * A foreground service only where Android allows one: a worker
             * refused one is kept by WorkManager as foreground all the same,
             * out of reach of Android's stops and frozen with the app while it
             * holds the sending. Else it runs plain: Android stops it after
             * some minutes and WorkManager starts it again.
             */
            val foreground = ForegroundPermit.mayStart(applicationContext)
            if (foreground && !show(UploadProgress(running = true))) {
                ForegroundPermit.refused(applicationContext)
                uploader.runAgainPlain()
                return Result.success()
            }
            var lastShown = 0L
            /**
             * A plain worker stays plain: when the app comes on the screen the
             * transfer job takes over (Android 14+), or the next start after
             * Android stops it gets a foreground service.
             */
            val end = uploader.runPasses(byJob = false) { progress ->
                val now = System.currentTimeMillis()
                if (foreground && now - lastShown > DeviceLoad.notificationGapMs(TransferJobs.visible)) {
                    lastShown = now
                    show(progress)
                }
            }
            uploader.cleanTemp()
            /**
             * The next run is set here, never by Result.retry(): WorkManager's
             * wait doubles from 30 seconds up to 5 hours, which looked like a
             * sending that stopped for good. Last, as nothing suspends after it.
             */
            uploader.nextRunAfter(end)?.let { uploader.scheduleAt(it) }
            /** Not after a cut or a limit: those wait for the run just set. */
            askAgain = end == VaultUploader.PassEnd.Done || end == VaultUploader.PassEnd.Elsewhere
            return Result.success()
        } catch (stopped: CancellationException) {
            /** Android stopped it (its time as a job, 6 hours a day of a foreground service from Android 15, a quota): WorkManager runs it again. */
            if (isStopped) uploader.stoppedBySystem(stopReason, byJob = false)
            throw stopped
        } finally {
            uploader.workerEnded(askAgain)
        }
    }

    private suspend fun show(progress: UploadProgress): Boolean = runCatching { setForeground(info(progress)) }.isSuccess

    override suspend fun getForegroundInfo(): ForegroundInfo = info(UploadProgress(running = true))

    private fun info(progress: UploadProgress): ForegroundInfo {
        VaultUploader.ensureChannel(applicationContext)
        val text = when {
            progress.active > 1 && progress.total > 0 ->
                "${progress.active} 件を同時に送信  ${formatSize(progress.speed)}/秒  残り ${progress.waitingFiles} 件"
            progress.current != null && progress.total > 0 ->
                "${progress.current.substringAfterLast('/')}  ${progress.sent * 100 / progress.total}%  ${formatSize(progress.speed)}/秒"
            else -> "暗号化して送信しています"
        } + if (progress.slowed) "（ペースを落としています）" else ""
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

/**
 * Every 15 minutes (with a network): files waiting and nothing sending means
 * a request was lost or Android held one back; a pass starts
 * ([VaultUploader.check]). It sends nothing itself.
 */
@HiltWorker
class VaultUploadCheckWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val uploader: VaultUploader,
    private val importer: VaultImporter,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        runCatching { importer.check() }
        runCatching { uploader.check() }
        return Result.success()
    }
}
