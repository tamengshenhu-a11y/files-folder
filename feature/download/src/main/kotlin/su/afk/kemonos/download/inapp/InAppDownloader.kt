package su.afk.kemonos.download.inapp

import android.app.DownloadManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import su.afk.kemonos.download.api.IDownloadSourceResolver
import su.afk.kemonos.download.api.ResolvedSource
import su.afk.kemonos.download.domain.model.DownloadManagerSnapshot
import su.afk.kemonos.download.receiver.DownloadCompletionHandler
import su.afk.kemonos.download.util.LoaderRow
import su.afk.kemonos.utils.DispatcherProvider
import su.afk.kemonos.utils.net.SourcePolitePolicy
import su.afk.kemonos.utils.net.SourceRequestPacer
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Загрузки, которые качает само приложение ([InAppTransfer]), — для очередей,
 * идущих в воркере с уведомлением.
 *
 * Снаружи выглядят как строки системного загрузчика: свой номер
 * (от [ID_BASE] — у системного номера маленькие, у ждущих места
 * отрицательные), те же статусы и причины. Поэтому список загрузок, счёт мест,
 * остановка и перенос готового работают с ними, ничего о них не зная.
 *
 * Сколько качать одновременно, решает очередь загрузок, как и для системного
 * ([su.afk.kemonos.download.util.DownloadUtil.awaitDownloadSlot]); здесь —
 * только страховка на тот же предел.
 */
@Singleton
internal class InAppDownloader @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val completion: dagger.Lazy<DownloadCompletionHandler>,
    /** Ссылки вида `gdrive://`: запрос за ними решается перед каждой попыткой. */
    private val sources: java.util.Optional<IDownloadSourceResolver>,
    /** Where the "busy" answers go, for the queue to pause that server ([su.afk.kemonos.download.util.DownloadUtil]). */
    private val pauses: su.afk.kemonos.download.util.ServerPauses,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val rows = ConcurrentHashMap<Long, InAppRow>()
    private val jobs = ConcurrentHashMap<Long, Job>()

    /**
     * Grows when a row is added, removed or changes its status (not on mere
     * progress): what watches the running count waits for this instead of
     * asking every second and a half while nothing runs.
     */
    private val changeCount = MutableStateFlow(0L)
    val changes: StateFlow<Long> = changeCount.asStateFlow()

    private fun noteChange() = changeCount.update { it + 1 }
    private val running = Semaphore(SourcePolitePolicy.MAX_ACTIVE_DOWNLOADS)
    private val log = InAppTransferLog(File(context.filesDir, "inapp-downloads.log"))
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    @Volatile
    private var loaded = false

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val transfer by lazy {
        val resolver = sources.orElse(null)
        InAppTransfer(
            client = client,
            userAgent = SourcePolitePolicy.userAgent(SourcePolitePolicy.APP_VERSION, SourcePolitePolicy.CONTACT),
            waitTurn = { SourceRequestPacer.awaitTurn() },
            network = ::networkState,
            resolve = { url, retry ->
                if (resolver != null && resolver.handles(url)) resolver.resolve(url, retry)
                else ResolvedSource.Http(url, rejectHtml = false)
            },
            onBusy = { url, retryAfter ->
                val server = if (resolver != null && resolver.handles(url)) SERVER_DRIVE_NAME else SERVER_SOURCE_NAME
                pauses.asked(server, System.currentTimeMillis(), retryAfter)
                /** The source asked to slow down: ask less often from now on, not only after the pause. */
                if (server == SERVER_SOURCE_NAME) {
                    SourceRequestPacer.gap.busy()
                    android.util.Log.i(TAG, "source busy (retry-after ${retryAfter?.div(1000)}s): one request every ${SourceRequestPacer.gap.currentMs()} ms now")
                }
            },
        )
    }

    fun isInApp(id: Long): Boolean = id >= ID_BASE

    /** A download of this downloader runs now (or waits for the network or its turn). */
    fun running(): Boolean = jobs.values.any { it.isActive }

    /** null: no resolver bound. */
    private fun resolverHandles(url: String): Boolean? = sources.orElse(null)?.handles(url)

    /** The address of one of this downloader's rows; null for others' (or before the log is read). */
    fun urlOf(id: Long): String? = rows[id]?.url

    /**
     * Ставит файл и сразу начинает качать: место и очередь к серверу уже
     * выстояны ([su.afk.kemonos.download.util.DownloadUtil.awaitDownloadSlot]).
     */
    suspend fun enqueue(
        url: String,
        destination: File,
        title: String,
        wifiOnly: Boolean,
        /** false: nobody waited for a turn at the source for this one; it waits its own. */
        turnTaken: Boolean = true,
    ): Long = withContext(dispatchers.io) {
        ensureLoaded()
        val id = nextId()
        val row = InAppRow(
            id = id,
            url = url,
            destination = destination.path,
            title = title,
            createdAtMs = System.currentTimeMillis(),
            wifiOnly = wifiOnly,
        )
        rows[id] = row
        synchronized(log) { log.added(row) }
        noteChange()
        start(id, turnTaken = turnTaken)
        id
    }

    /**
     * Продолжает загрузки, оборванные смертью процесса (обновление,
     * система), с того байта, где они встали. Каждая встаёт в очередь к
     * серверу заново.
     *
     * @return сколько продолжено.
     */
    suspend fun resume(ids: Collection<Long>): Int = withContext(dispatchers.io) {
        ensureLoaded()
        /** A queue and the app's start may both resume the same row: one at a time, so it starts once. */
        resumeGate.withLock { resumeLocked(ids) }
    }

    /**
     * Every download of this downloader the last process left unfinished:
     * single downloads and restarts have no queue to resume them.
     */
    suspend fun resumeAll(): Int = withContext(dispatchers.io) {
        ensureLoaded()
        resumeGate.withLock { resumeLocked(rows.values.filter { !it.isFinal }.map { it.id }) }
    }

    private fun resumeLocked(ids: Collection<Long>): Int {
        var resumed = 0
        ids.filter(::isInApp).forEach { id ->
            val row = rows[id] ?: return@forEach
            if (row.isFinal || jobs[id]?.isActive == true) return@forEach
            update(id) { it.copy(status = DownloadManager.STATUS_PENDING, reason = 0, modifiedAtMs = System.currentTimeMillis()) }
            start(id, turnTaken = false)
            resumed++
        }
        return resumed
    }

    private val resumeGate = kotlinx.coroutines.sync.Mutex()

    /**
     * Снимает загрузку, как `DownloadManager.remove`: недокачанное удаляется,
     * а готовый файл — только если он ещё лежит во временной папке.
     */
    suspend fun remove(id: Long): Int = withContext(dispatchers.io) {
        ensureLoaded()
        jobs.remove(id)?.cancelAndJoin()
        val row = rows.remove(id) ?: return@withContext 0
        row.partFile.delete()
        if (row.status == DownloadManager.STATUS_SUCCESSFUL) {
            row.localPath?.let(::File)?.takeIf { it.isFile && it.path.startsWith(File(row.destination).parentFile?.path ?: "\u0000") }?.delete()
        }
        synchronized(log) { log.removed(id) }
        noteChange()
        1
    }

    suspend fun snapshots(ids: Collection<Long>): Map<Long, DownloadManagerSnapshot> = withContext(dispatchers.io) {
        ensureLoaded()
        ids.mapNotNull { id -> rows[id]?.let { id to it.snapshot() } }.toMap()
    }

    suspend fun status(id: Long): Int? = withContext(dispatchers.io) {
        ensureLoaded()
        rows[id]?.status
    }

    /** Строки с этими статусами ([DownloadManager.STATUS_RUNNING] | …): для счёта мест. */
    suspend fun rowsWithStatus(statusMask: Int): List<LoaderRow> = withContext(dispatchers.io) {
        ensureLoaded()
        rows.values.filter { it.status and statusMask != 0 }
            .map { LoaderRow(id = it.id, status = it.status, reason = it.reason, lastModifiedMs = it.modifiedAtMs) }
    }

    private fun start(id: Long, turnTaken: Boolean) {
        /** Ленивый: в [jobs] — раньше, чем она успеет кончиться и себя оттуда убрать. */
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val row = rows[id] ?: return@launch
            val outcome = running.withPermit {
                transfer.run(
                    url = row.url,
                    destination = File(row.destination),
                    wifiOnly = row.wifiOnly,
                    turnTaken = turnTaken,
                ) { state -> onState(id, state) }
            }
            val ended = System.currentTimeMillis()
            when (outcome) {
                is TransferOutcome.Done -> update(id) {
                    if (resolverHandles(row.url) == false) SourceRequestPacer.gap.went()
                    it.copy(
                        status = DownloadManager.STATUS_SUCCESSFUL,
                        reason = 0,
                        totalBytes = outcome.bytes,
                        doneBytes = outcome.bytes,
                        localPath = outcome.file.path,
                        modifiedAtMs = ended,
                    )
                }
                is TransferOutcome.Failed -> {
                    /** Неудача окончательная: недокачанное во временной папке никому не нужно. */
                    row.partFile.delete()
                    update(id) { it.copy(status = DownloadManager.STATUS_FAILED, reason = outcome.reason, doneBytes = 0L, modifiedAtMs = ended) }
                }
            }
            jobs.remove(id, coroutineContext.job)
            /** Как DOWNLOAD_COMPLETE у системного: «файла нет», перенос, ждущие места. */
            runCatching { completion.get().handle(id) }
                .onFailure { android.util.Log.w(TAG, "completion handling failed", it) }
        }
        jobs[id] = job
        job.start()
    }

    /** Байты — только в памяти; статус и причина — ещё и в журнал. */
    private fun onState(id: Long, state: TransferState) {
        var changed = false
        /** computeIfPresent: снятую ([remove]) строку запоздалый отчёт не вернёт. */
        val next = rows.computeIfPresent(id) { _, before ->
            changed = before.status != state.status || before.reason != state.reason
            before.copy(
                status = state.status,
                reason = state.reason,
                doneBytes = state.doneBytes,
                totalBytes = if (state.totalBytes >= 0) state.totalBytes else before.totalBytes,
                modifiedAtMs = if (changed) System.currentTimeMillis() else before.modifiedAtMs,
            )
        } ?: return
        if (changed) {
            synchronized(log) { log.changed(next) }
            noteChange()
        }
    }

    private fun update(id: Long, change: (InAppRow) -> InAppRow) {
        val next = rows.computeIfPresent(id) { _, row -> change(row) } ?: return
        synchronized(log) {
            log.changed(next)
            log.compactIfLarge(rows.values)
        }
        noteChange()
    }

    private fun InAppRow.snapshot(): DownloadManagerSnapshot {
        val done = if (status == DownloadManager.STATUS_SUCCESSFUL) totalBytes else doneBytes
        return DownloadManagerSnapshot(
            title = title,
            status = status,
            reason = reason,
            bytesDownloaded = done,
            totalBytes = totalBytes,
            mediaType = null,
            remoteUri = url,
            localUri = localPath?.let { android.net.Uri.fromFile(File(it)).toString() },
            lastModifiedMs = modifiedAtMs,
        )
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(log) {
            if (loaded) return
            rows.putAll(log.load())
            loaded = true
        }
    }

    /** Номера не повторяются и после смерти процесса: счётчик — на диске, и не меньше уже выданных. */
    private fun nextId(): Long = synchronized(prefs) {
        val stored = prefs.getLong(KEY_NEXT_ID, ID_BASE + 1)
        val seen = (rows.keys.maxOrNull() ?: ID_BASE) + 1
        val id = maxOf(stored, seen)
        prefs.edit().putLong(KEY_NEXT_ID, id + 1).commit()
        id
    }

    private fun networkState(wifiOnly: Boolean): NetworkState {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkState.READY
        val caps = runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }.getOrNull()
            ?: return NetworkState.NONE
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return NetworkState.NONE
        if (wifiOnly && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return NetworkState.METERED
        return NetworkState.READY
    }

    companion object {
        /** Номера загрузок приложения: системный загрузчик до таких не дойдёт. */
        const val ID_BASE = 1_000_000_000_000L
        private const val PREFS = "inapp_downloads"
        private const val KEY_NEXT_ID = "next_id"
        private const val TAG = "KemonosBulk"

        /** The same names as the queue's ([su.afk.kemonos.download.util.DownloadUtil]). */
        const val SERVER_SOURCE_NAME = "source"
        const val SERVER_DRIVE_NAME = "drive"
    }
}
