package su.afk.kemonos.download.domain.usecase

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import su.afk.kemonos.download.api.IDownloadQueueControl
import su.afk.kemonos.download.domain.repository.DownloadManagerDataSource
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import javax.inject.Inject
import javax.inject.Singleton
import su.afk.kemonos.utils.DispatcherProvider

@Singleton
internal class DownloadQueueControl @Inject constructor(
    private val trackedDownloads: ITrackedDownloadsRepository,
    private val downloadManager: DownloadManagerDataSource,
    private val stopDownloadUseCase: StopDownloadUseCase,
    private val feeder: DownloadFeeder,
    private val dispatchers: DispatcherProvider,
) : IDownloadQueueControl {

    /**
     * DownloadManager не отдаёт подписку на статусы, поэтому опрашиваем.
     * Интервал крупный: счётчик нужен, только чтобы показать или спрятать
     * кнопку остановки.
     */
    override fun observeActiveCount(): Flow<Int> = channelFlow {
        /**
         * While nothing has run for a while, the next look waits for a change
         * instead (a download added, removed, or changing status), or a long
         * timeout: the app open in the background with nothing to download
         * asked the downloaders every 1.5 s for hours (about 2% of a core).
         */
        val poke = Channel<Unit>(Channel.CONFLATED)
        launch { merge(trackedDownloads.changes(), downloadManager.changes()).collect { poke.trySend(Unit) } }
        val pace = LookPace()
        while (true) {
            /** This look sees every change made before it. */
            poke.tryReceive()
            val count = activeIds().size
            send(count)
            if (pace.quietAfter(count)) {
                withTimeoutOrNull(QUIET_LOOK_MS) { poke.receive() }
            } else {
                delay(POLL_INTERVAL_MS)
            }
        }
    }.distinctUntilChanged()

    override suspend fun stopAll() {
        activeIds().forEach { id -> stopDownloadUseCase(id) }
    }

    override suspend fun abortAll() {
        val tracked = trackedDownloads.observeAll().first()

        tracked.forEach { item ->
            runCatching { downloadManager.remove(item.downloadId) }
            trackedDownloads.delete(item.downloadId)
        }
    }

    /** Не разом: перезапуски уходят загрузчику по мере мест ([DownloadFeeder]). */
    override suspend fun restartStopped(): Int {
        val stopped = trackedDownloads.observeAll().first()
            .filter { it.lastErrorLabel == USER_STOPPED_LABEL }

        feeder.restartLater(stopped)
        return stopped.size
    }

    override fun kickWaiting() = feeder.kick()

    /**
     * Что в работе: у загрузчика качается, ждёт или на паузе — и то, что ждёт
     * места в списке. Последнее тоже часть очереди: иначе «Остановить всё» его
     * пропустило бы, и раздатчик отдал бы его загрузчику уже после остановки.
     */
    private suspend fun activeIds(): List<Long> = withContext(dispatchers.io) {
        /** Only the few running and waiting rows: the tracked list keeps thousands for weeks. */
        val waiting = trackedDownloads.withErrorLabel(WAITING_LABEL).map(TrackedDownload::downloadId)
        val active = downloadManager.activeIds()
        val running = if (active.isEmpty()) emptyList() else trackedDownloads.byIds(active).map(TrackedDownload::downloadId)
        (waiting + running).distinct()
    }

    private companion object {
        const val POLL_INTERVAL_MS = 1500L

        /** A look now and then even without a change heard (the system downloader tells nobody). */
        const val QUIET_LOOK_MS = 30_000L
    }
}

/**
 * When the next look at the running count comes: 1.5 s later while
 * something runs or ran a moment ago, on a change once [quietAfter] looks in
 * a row found nothing (about ten seconds).
 */
internal class LookPace(private val quietAfter: Int = QUIET_AFTER_LOOKS) {
    private var idleLooks = 0

    /** true: the next look waits for a change (or a long timeout). */
    fun quietAfter(count: Int): Boolean {
        idleLooks = if (count > 0) 0 else idleLooks + 1
        return idleLooks >= quietAfter
    }

    private companion object {
        const val QUIET_AFTER_LOOKS = 7
    }
}
