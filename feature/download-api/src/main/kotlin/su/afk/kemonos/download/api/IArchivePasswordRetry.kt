package su.afk.kemonos.download.api

/**
 * Повторная распаковка архива паролем, который ввёл человек.
 *
 * В сборках без распаковки набор пустой, и кнопка на экране загрузок ничего не делает.
 */
interface IArchivePasswordRetry {
    suspend fun retry(downloadId: Long, password: String): Boolean
}
