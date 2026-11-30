package su.afk.kemonos.download.domain.usecase

import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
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
    override fun observeActiveCount(): Flow<Int> = flow {
        while (true) {
            emit(activeIds().size)
            delay(POLL_INTERVAL_MS)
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
        val tracked: List<TrackedDownload> = trackedDownloads.observeAll().first()
        if (tracked.isEmpty()) return@withContext emptyList()

        val active = downloadManager.activeIds()

        tracked.mapNotNull { item ->
            if (item.lastErrorLabel == WAITING_LABEL) return@mapNotNull item.downloadId
            item.downloadId.takeIf { it in active }
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 1500L
    }
}
