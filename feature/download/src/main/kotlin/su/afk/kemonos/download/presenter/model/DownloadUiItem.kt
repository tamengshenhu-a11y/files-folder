package su.afk.kemonos.download.presenter.model

import android.app.DownloadManager
import su.afk.kemonos.download.api.DownloadFailures
import su.afk.kemonos.download.api.IDownloadRelocation
import su.afk.kemonos.download.domain.model.DownloadManagerSnapshot
import su.afk.kemonos.storage.api.repository.download.TrackedDownload

internal data class DownloadUiItem(
    val downloadId: Long,
    val title: String,
    val status: Int,
    val reasonCode: Int?,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val mediaType: String?,
    val remoteUri: String?,
    val localUri: String?,
    val lastModifiedMs: Long?,
    val note: String? = null,
) {
    /** Ещё в работе: только такие имеет смысл останавливать. */
    val isStoppable: Boolean
        get() = status == DownloadManager.STATUS_RUNNING ||
                status == DownloadManager.STATUS_PENDING ||
                status == DownloadManager.STATUS_PAUSED

    /**
     * Файла у источника нет (404, 410): повтор ответит так же, поэтому ни
     * кнопки, ни места во «Всё заново» у такой строки нет.
     */
    val isGone: Boolean
        get() = status == DownloadManager.STATUS_FAILED && DownloadFailures.isGone(reasonCode)

    val isRestartable: Boolean
        get() = status != DownloadManager.STATUS_SUCCESSFUL &&
                status != DownloadManager.STATUS_RUNNING &&
                status != DownloadManager.STATUS_PENDING &&
                !isGone

    /**
     * Готовый файл, перенесённый приложением после загрузчика, показывается
     * и открывается там, где он теперь, а не там, куда его записал загрузчик.
     */
    fun relocated(relocation: IDownloadRelocation): DownloadUiItem {
        if (status != DownloadManager.STATUS_SUCCESSFUL) return this
        val uri = localUri ?: return this
        val path = runCatching { android.net.Uri.parse(uri) }.getOrNull()
            ?.takeIf { it.scheme.equals("file", ignoreCase = true) }
            ?.path ?: return this
        val now = relocation.currentPath(path) ?: return this
        return copy(localUri = android.net.Uri.fromFile(java.io.File(now)).toString())
    }

    companion object {
        const val STATUS_REMOVED = -1

        fun from(
            tracked: TrackedDownload,
            snapshot: DownloadManagerSnapshot?,
            speedBytesPerSec: Long,
        ): DownloadUiItem {
            /**
             * Ждёт места у загрузчика ([su.afk.kemonos.download.domain.usecase.DownloadFeeder]):
             * для человека это «В очереди», что бы ни осталось у загрузчика от прошлой попытки.
             */
            if (tracked.lastErrorLabel == su.afk.kemonos.download.domain.usecase.WAITING_LABEL) {
                return DownloadUiItem(
                    downloadId = tracked.downloadId,
                    title = tracked.fileName ?: snapshot?.title ?: "download-${tracked.downloadId}",
                    status = DownloadManager.STATUS_PENDING,
                    reasonCode = null,
                    bytesDownloaded = 0L,
                    totalBytes = -1L,
                    speedBytesPerSec = 0L,
                    mediaType = snapshot?.mediaType,
                    remoteUri = tracked.url,
                    localUri = null,
                    lastModifiedMs = tracked.lastSeenAtMs,
                    note = null,
                )
            }
            if (snapshot == null) {
                return DownloadUiItem(
                    downloadId = tracked.downloadId,
                    title = tracked.fileName ?: "download-${tracked.downloadId}",
                    status = STATUS_REMOVED,
                    reasonCode = null,
                    bytesDownloaded = 0L,
                    totalBytes = -1L,
                    speedBytesPerSec = 0L,
                    mediaType = null,
                    remoteUri = tracked.url,
                    localUri = null,
                    lastModifiedMs = null,
                    note = tracked.lastErrorLabel,
                )
            }

            val reasonCode = snapshot.reason.takeIf {
                snapshot.status == DownloadManager.STATUS_FAILED || snapshot.status == DownloadManager.STATUS_PAUSED
            }

            return DownloadUiItem(
                downloadId = tracked.downloadId,
                title = snapshot.title?.takeIf { it.isNotBlank() } ?: tracked.fileName
                ?: "download-${tracked.downloadId}",
                status = snapshot.status,
                reasonCode = reasonCode,
                bytesDownloaded = snapshot.bytesDownloaded,
                totalBytes = snapshot.totalBytes,
                speedBytesPerSec = speedBytesPerSec,
                mediaType = snapshot.mediaType,
                remoteUri = snapshot.remoteUri ?: tracked.url,
                localUri = snapshot.localUri,
                lastModifiedMs = snapshot.lastModifiedMs,
                note = tracked.lastErrorLabel,
            )
        }

    }
}
