package su.afk.kemonos.vault.store

import android.app.Notification
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.core.content.getSystemService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import su.afk.kemonos.vault.ui.formatSize
import javax.inject.Inject

/**
 * Android 14 and later: the sending, and an import, as a user-initiated data
 * transfer job ([TransferJobService]), the kind Android made for long
 * transfers the person started. A foreground service of the data sync type
 * (the worker's) may run 6 hours a day in all from Android 15 and is then
 * stopped until the app is opened again; this job has no such limit and goes
 * on while there is a network and something to send.
 *
 * Android lets an app start one only while it is on the screen: kicks then
 * start the job ([offer]); the rest of the time the worker sends, and the job
 * takes over the next time the app is opened ([VaultUploader.appShown]).
 */
object TransferJobs {
    const val JOB_ID = 61_101
    const val NOTIFICATION_ID = 61_004

    /** An activity of the app is on the screen (kept by [su.afk.kemonos.vault.VaultApp]). */
    @Volatile var visible = false

    /** The job runs now, in this process. */
    @Volatile var active = false
        private set

    /** When the job was asked for and has not started yet (0: none). */
    @Volatile private var scheduledAt = 0L

    /** A job asked for that has not started by then (no network yet, Android busy): the worker may send meanwhile. */
    private const val START_WAIT_MS = 60_000L

    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /**
     * true when the job runs or is about to (it looks at the outbox and the
     * import by itself); false when a worker has to send. A job asked for
     * that has not started within a minute is not waited for: the worker
     * sends too, and the job takes over if it starts. [force] (the person,
     * or the app coming on the screen) asks for it anew.
     */
    fun offer(context: Context, estimatedBytes: Long, force: Boolean = false): Boolean {
        if (!supported()) return false
        if (active) return true
        val now = System.currentTimeMillis()
        val asked = scheduledAt
        if (asked != 0L && !force) return now - asked < START_WAIT_MS
        if (!visible) return false
        return schedule(context, estimatedBytes, now)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun schedule(context: Context, estimatedBytes: Long, now: Long): Boolean = try {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val info = JobInfo.Builder(JOB_ID, ComponentName(context, TransferJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setEstimatedNetworkBytes(0, if (estimatedBytes > 0) estimatedBytes else JobInfo.NETWORK_BYTES_UNKNOWN.toLong())
            .build()
        val ok = scheduler != null && scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
        if (ok) scheduledAt = now
        ok
    } catch (error: Exception) {
        /** Not allowed now (the app left the screen a moment ago) or refused: the worker sends. */
        false
    }

    /** Starts of the job, so the end of an earlier start never marks a later one as ended. */
    private var starts = 0

    /** The job started: its number, for [ended]. */
    @Synchronized
    internal fun started(): Int {
        active = true
        scheduledAt = 0L
        return ++starts
    }

    @Synchronized
    internal fun ended(start: Int) {
        if (start == starts) active = false
    }

    /** One notification for the job: the import (if one runs) and the sending. */
    internal fun notification(context: Context, upload: UploadProgress, import: ImportProgress): Notification {
        VaultUploader.ensureChannel(context)
        val sending = when {
            upload.active > 0 ->
                "送信中 ${upload.active} 件  ${formatSize(upload.speed)}/秒  残り ${upload.waitingFiles} 件（${formatSize(upload.waitingBytes)}）"
            upload.waitingFiles > 0 -> "送信待ち ${upload.waitingFiles} 件（${formatSize(upload.waitingBytes)}）"
            else -> "送信待ちはありません"
        } + if (upload.slowed) "（ペースを落としています）" else ""
        val importing = if (import.running) {
            when (import.stage) {
                ImportStage.SCANNING -> "取り込み: フォルダを読んでいます（${import.found} 件）"
                ImportStage.WAITING -> "取り込み: 送信の空きを待っています（${import.handled} / ${import.total}）"
                ImportStage.CONFIRMING -> "取り込み: 送信済みの元ファイルを消しています（残り ${import.toDelete} 件）"
                else -> "取り込み: ${import.handled} / ${import.total}"
            }
        } else null
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, NOTIFICATION_ID, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return NotificationCompat.Builder(context, VaultUploader.CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Google ドライブへ保存中（暗号化）")
            .setContentText(importing ?: sending)
            .setStyle(NotificationCompat.BigTextStyle().bigText(listOfNotNull(importing, sending).joinToString("\n")))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply {
                when {
                    import.running && import.total > 0 && import.stage != ImportStage.SCANNING ->
                        setProgress(import.total, import.handled, false)
                    upload.total > 0 -> setProgress(1000, (upload.sent * 1000 / upload.total).toInt(), false)
                }
                if (open != null) setContentIntent(open)
            }
            .build()
    }
}

/**
 * What Android allows a worker now ([ForegroundRule]): a foreground service,
 * or a plain run. Keeps when Android last refused one or stopped one for its
 * time limit, until the app is opened again (which gives the hours back).
 */
object ForegroundPermit {
    private const val PREFS = "vault_upload_state"
    private const val KEY_REFUSED_AT = "foreground_refused_at"

    /** When Android last refused (0: not since the app was last on the screen); read once. */
    @Volatile private var refusedAt: Long? = null

    private fun refusedAt(context: Context): Long =
        refusedAt ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_REFUSED_AT, 0L).also { refusedAt = it }

    private fun keep(context: Context, at: Long) {
        refusedAt = at
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putLong(KEY_REFUSED_AT, at) }
    }

    /** The person set the app's battery use to unrestricted: Android lets it start one from the background. */
    fun unrestricted(context: Context): Boolean =
        context.getSystemService<PowerManager>()?.isIgnoringBatteryOptimizations(context.packageName) == true

    fun mayStart(context: Context): Boolean = ForegroundRule.mayStart(
        sdk = Build.VERSION.SDK_INT,
        visible = TransferJobs.visible,
        unrestricted = unrestricted(context),
        refusedAt = refusedAt(context),
        now = System.currentTimeMillis(),
    )

    /** Android refused one, or stopped one at its time limit: plain workers until the app is opened. */
    fun refused(context: Context) = keep(context, System.currentTimeMillis())

    /** The app came on the screen: Android allows one again. */
    fun shown(context: Context) {
        if (refusedAt(context) != 0L) keep(context, 0L)
    }
}

/**
 * The user-initiated transfer job: sends the outbox and runs a requested
 * import, until neither has anything left. Stopped by Android (no network,
 * the system), it is started again by it and goes on where it was; stopped by
 * the person from the task manager, it stays stopped until they ask again.
 */
@AndroidEntryPoint
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class TransferJobService : JobService() {

    @Inject
    lateinit var uploader: VaultUploader

    @Inject
    lateinit var importer: VaultImporter

    /** Downloads outside a queue ([su.afk.kemonos.download.api.IDownloadStaging.startedOutsideQueue]): the job stays while they run. */
    @Inject
    lateinit var downloads: su.afk.kemonos.download.api.IDownloadUtil

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** One start of the job. */
    private class Run {
        @Volatile var work: Job? = null
        /** Android stopped it ([onStopJob]): it is no longer ours to finish. */
        @Volatile var stopped = false
        @Volatile var byPerson = false
    }

    @Volatile private var current: Run? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val start = TransferJobs.started()
        val run = Run()
        current = run
        /** Android asks for the notification at once. */
        show(params)
        run.work = scope.launch {
            try {
                run(params)
            } catch (cancelled: CancellationException) {
                /** Stopped: [onStopJob] said whether it runs again. */
            } catch (error: Throwable) {
                /** Never left running: the worker and the check go on. */
            } finally {
                withContext(NonCancellable) {
                    if (!run.stopped) runCatching { jobFinished(params, false) }
                    TransferJobs.ended(start)
                    uploader.jobEnded()
                    importer.jobEnded(run.byPerson)
                    /**
                     * A download outside a queue that began while this run was
                     * ending found the job still active and asked for none: a
                     * new run for it (while the app is on the screen; else the
                     * next start from the screen takes it up).
                     */
                    if (!run.byPerson && downloads.appDownloadsRunning()) {
                        TransferJobs.offer(applicationContext, estimatedBytes = 0)
                    }
                }
            }
        }
        return true
    }

    /**
     * The network changed (Wi-Fi, a VPN coming and going): transfers find
     * their own way, and without this Android logged a warning each time.
     */
    override fun onNetworkChanged(params: JobParameters) = Unit

    override fun onStopJob(params: JobParameters): Boolean {
        val reason = params.stopReason
        current?.let { run ->
            run.stopped = true
            run.byPerson = reason == JobParameters.STOP_REASON_USER
            run.work?.cancel()
        }
        uploader.stoppedBySystem(reason, byJob = true)
        if (reason == JobParameters.STOP_REASON_USER) importer.stoppedByPerson()
        /** Run again when Android allows, unless the person (or the app) stopped it. */
        return reason != JobParameters.STOP_REASON_USER && reason != JobParameters.STOP_REASON_CANCELLED_BY_APP
    }

    private suspend fun run(params: JobParameters) = coroutineScope {
        val shower = launch {
            while (true) {
                delay(DeviceLoad.notificationGapMs(TransferJobs.visible))
                show(params)
                runCatching {
                    val sent = uploader.sentSinceStart()
                    updateTransferredNetworkBytes(params, 0, sent)
                    updateEstimatedNetworkBytes(params, 0, sent + uploader.progress.value.waitingBytes)
                }
            }
        }
        val imports = launch { importer.serve() }
        while (true) {
            val end = uploader.runPasses(byJob = true) { }
            when (end) {
                VaultUploader.PassEnd.Done, VaultUploader.PassEnd.Elsewhere -> {
                    if (uploader.waitsForPerson()) {
                        /**
                         * Only the person can go on (open the vault, allow
                         * Google again): no pass by itself. An import may still
                         * copy: a look a minute, or at once when they act.
                         */
                        if (!importer.busy() && !downloads.appDownloadsRunning()) break
                        uploader.waitOrNudge(PERSON_LOOK_MS)
                        continue
                    }
                    /** An import still copies: its files come, and go up here. */
                    /** …or a download outside a queue runs: its file goes up here when done. */
                    if (importer.busy() || uploader.hasPending() || downloads.appDownloadsRunning()) {
                        uploader.awaitFiles(IDLE_MS)
                        continue
                    }
                    uploader.nextRunAfter(end, byJob = true)?.let { uploader.scheduleAt(it) }
                    break
                }
                VaultUploader.PassEnd.Soon -> {
                    /** Cut off (network, Drive busy): wait here a few minutes, then go on. */
                    uploader.waitOrNudge(uploader.retryDelay())
                }
                is VaultUploader.PassEnd.At -> {
                    /** A limit for hours: a run is set for then; an import waiting for room stops by itself. */
                    uploader.scheduleAt(end.time)
                    while (importer.busy()) delay(IDLE_MS)
                    break
                }
            }
        }
        imports.cancel()
        shower.cancel()
    }

    private fun show(params: JobParameters) {
        runCatching {
            setNotification(
                params,
                TransferJobs.NOTIFICATION_ID,
                TransferJobs.notification(this, uploader.progress.value, importer.progress.value),
                JOB_END_NOTIFICATION_POLICY_REMOVE,
            )
        }
    }

    override fun onDestroy() {
        current?.work?.cancel()
        super.onDestroy()
    }

    private companion object {
        /** While an import copies and nothing waits: look again after this (or at once when files come). */
        const val IDLE_MS = 15_000L
        /** While a pass waits for the person and an import copies: a look this often. */
        const val PERSON_LOOK_MS = 60_000L
    }
}
