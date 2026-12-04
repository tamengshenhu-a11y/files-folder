package su.afk.kemonos.download.api

import java.io.File

/**
 * Куда системный загрузчик пишет файл, пока он качается.
 *
 * Не привязан — как и было: Downloads/<папка приложения>/… Приложение,
 * которое не хочет ничего класть в Downloads, отдаёт сюда свою личную папку
 * (Android/data/<пакет>/files/…): загрузчику туда писать можно, а готовый
 * файл переносит на место само приложение.
 */
interface IDownloadStaging {
    /** Корень, под которым повторяется та же раскладка `<папка>/<автор>/<пост>/<имя>`. */
    fun root(): File

    /**
     * Файлы очередей, идущих в воркере с уведомлением, качает само приложение,
     * а не системный загрузчик ([IDownloadUtil.enqueueQueueDownload]).
     *
     * Системный на Android 16 подчиняется квоте заданий приложения и в фоне
     * встаёт; свой качает, пока воркер на переднем плане. false — как было.
     */
    fun transfersInProcess(): Boolean = false

    /**
     * A file outside any queue (one download, a restart from the list, a
     * creator's posts) went to the app's own downloader, because the system
     * one cannot write into [root]. The app keeps itself running for it in
     * the background ([IDownloadUtil.appDownloadsRunning]): no queue worker does.
     */
    fun startedOutsideQueue() {}
}
