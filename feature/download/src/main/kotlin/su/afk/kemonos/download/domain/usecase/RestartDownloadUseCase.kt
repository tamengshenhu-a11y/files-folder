package su.afk.kemonos.download.domain.usecase

import su.afk.kemonos.download.api.IDownloadUtil
import su.afk.kemonos.download.domain.repository.DownloadManagerDataSource
import su.afk.kemonos.storage.api.repository.download.ITrackedDownloadsRepository
import su.afk.kemonos.storage.api.repository.download.TrackedDownload
import javax.inject.Inject

internal class RestartDownloadUseCase @Inject constructor(
    private val downloadManagerDataSource: DownloadManagerDataSource,
    private val downloadUtil: IDownloadUtil,
    private val trackedDownloadsRepository: ITrackedDownloadsRepository,
) {
    suspend operator fun invoke(trackedDownload: TrackedDownload): Long {
        /** У записи из пачки, ещё не отданной загрузчику, номер отрицательный и строки у него нет. */
        if (trackedDownload.downloadId >= 0) downloadManagerDataSource.remove(trackedDownload.downloadId)
        val newId = downloadUtil.enqueueSystemDownload(
            url = trackedDownload.url,
            fileName = trackedDownload.fileName,
            service = trackedDownload.service,
            creatorName = trackedDownload.creatorName,
            postId = trackedDownload.postId,
            postTitle = trackedDownload.postTitle,
            /** Имя уже собрано при первой постановке — пересобирать его нельзя. */
            overrideName = trackedDownload.fileName,
        )
        if (newId != trackedDownload.downloadId) {
            trackedDownloadsRepository.delete(trackedDownload.downloadId)
        }
        return newId
    }
}
