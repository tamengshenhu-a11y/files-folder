package su.afk.kemonos.download.api

/**
 * Останавливает обход, который ставит файлы в системный загрузчик.
 *
 * Экран загрузок сам об этом обходе не знает. Пустой набор значит, что
 * ставить файлы пачкой в этой сборке некому.
 */
interface IBulkDownloadCanceller {
    suspend fun cancelQueuedWork()

    /** Эти ссылки текущий обход больше не ставит, даже если запись о них стёрли. */
    suspend fun forgetUrls(urls: Collection<String>)
}
