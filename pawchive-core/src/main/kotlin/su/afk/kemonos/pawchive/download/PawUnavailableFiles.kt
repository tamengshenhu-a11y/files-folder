package su.afk.kemonos.pawchive.download

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import su.afk.kemonos.storage.api.repository.download.IDeadSourceFilesRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Файлы, которые скачать нельзя: источник ответил «такого нет» (404, 410 —
 * [su.afk.kemonos.download.api.DownloadFailures]).
 *
 * Записывает их фича загрузок, как только загрузка так кончилась
 * ([IDeadSourceFilesRepository]); здесь они сверяются по сути файла
 * ([FileIdentity]), а не по адресу: тот же файл с другим хостом или другим
 * `?f=` — всё тот же. Очередь их больше не запрашивает, а список постов не
 * считает: иначе пост, у которого файл удалили у источника, навсегда
 * выглядел недокачанным, а «Все» снова и снова ставили эти 404.
 */
@Singleton
class PawUnavailableFiles @Inject constructor(
    private val dead: IDeadSourceFilesRepository,
) {

    /** Ключи [FileIdentity] всех списанных сейчас. Пусто, если база не ответила: лучше лишний запрос, чем пропуск. */
    suspend fun keys(): Set<String> =
        runCatching { dead.allUrls() }.getOrDefault(emptyList())
            .mapNotNullTo(HashSet()) { FileIdentity.keyOf(it) }

    /** Те же ключи — заново с каждой новой записью. */
    fun observeKeys(): Flow<Set<String>> = dead.observeCount().distinctUntilChanged().map { keys() }

    fun observeCount(): Flow<Int> = dead.observeCount()

    /** Не файл, а ссылка, которой у источника нет (удалённая папка Drive): обход её больше не открывает. */
    suspend fun markGone(url: String) {
        runCatching { dead.markDead(url = url, httpCode = GONE_CODE) }
    }

    /**
     * A file of a post the source answered "gone" for twice ([PostTriage]):
     * written down without asking for it. Its own code, so it can be told
     * from a real answer.
     */
    suspend fun markInferredGone(url: String) {
        runCatching { dead.markDead(url = url, httpCode = INFERRED_CODE) }
    }

    /** На случай, если источник вернул файлы: следующая очередь попробует их снова. */
    suspend fun clear() {
        runCatching { dead.clear() }
    }

    private companion object {
        const val GONE_CODE = 404

        /** Not asked: its post answered "gone" for other files. */
        const val INFERRED_CODE = 0
    }
}
