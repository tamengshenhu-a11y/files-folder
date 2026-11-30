package su.afk.kemonos.download.util

import android.app.DownloadManager

/**
 * Место в очереди занимают только загрузки, которые прямо сейчас идут или
 * ждут старта. Ошибочная, в том числе 404, место освобождает сразу.
 */
internal fun statusOccupiesDownloadSlot(status: Int): Boolean =
    status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_RUNNING

internal fun hasDownloadRoom(
    running: Int,
    outstanding: Int,
    cap: Int,
    maxOutstanding: Int,
): Boolean = running < cap && outstanding < maxOutstanding
