package su.afk.kemonos.download.domain.usecase

import android.app.DownloadManager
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
    private val restartDownloadUseCase: RestartDownloadUseCase,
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

    override suspend fun restartStopped(): Int {
        val stopped = trackedDownloads.observeAll().first()
            .filter { it.lastErrorLabel == USER_STOPPED_LABEL }

        stopped.forEach { restartDownloadUseCase(it) }
        return stopped.size
    }

    private suspend fun activeIds(): List<Long> = withContext(dispatchers.io) {
        val tracked: List<TrackedDownload> = trackedDownloads.observeAll().first()
        if (tracked.isEmpty()) return@withContext emptyList()

        val snapshots = downloadManager.querySnapshots(tracked.map { it.downloadId })

        tracked.mapNotNull { item ->
            val status = snapshots[item.downloadId]?.status ?: return@mapNotNull null
            item.downloadId.takeIf { status in ACTIVE_STATUSES }
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 1500L

        val ACTIVE_STATUSES = setOf(
            DownloadManager.STATUS_RUNNING,
            DownloadManager.STATUS_PENDING,
            DownloadManager.STATUS_PAUSED,
        )
    }
}
