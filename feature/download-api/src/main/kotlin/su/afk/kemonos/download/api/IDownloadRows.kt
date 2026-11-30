package su.afk.kemonos.download.api

/**
 * Строка загрузки у того, кто её качает, — у системного загрузчика или у
 * самого приложения ([IDownloadUtil.enqueueQueueDownload]).
 *
 * @param status и [reason] — значения `android.app.DownloadManager`.
 * @param localUri file:// готового файла, пока он там, куда его записали.
 */
data class DownloadRow(
    val id: Long,
    val status: Int,
    val reason: Int,
    val localUri: String?,
    val bytesSoFar: Long,
    val totalBytes: Long,
    val lastModifiedMs: Long,
)

/** Чтение строк загрузок по номерам — обоих загрузчиков сразу. */
interface IDownloadRows {
    /** Строки этих загрузок; о каких загрузчик не знает — тех в ответе нет. */
    suspend fun rows(ids: Collection<Long>): Map<Long, DownloadRow>
}
