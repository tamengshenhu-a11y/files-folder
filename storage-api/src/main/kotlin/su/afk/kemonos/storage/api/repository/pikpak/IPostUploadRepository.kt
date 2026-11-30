package su.afk.kemonos.storage.api.repository.pikpak

/**
 * Что приложение уже довело до облака.
 *
 * Ведётся по собственным действиям и потому отвечает точно. Сверка с самим
 * облаком остаётся, но уходит на второй план: она нужна там, где записи ещё
 * нет — автор выгружен прошлой версией или с другого устройства, — и заодно
 * эту запись создаёт. Так дорогая и хрупкая проверка по именам файлов
 * случается один раз на пост, а не на каждый обход ленты.
 */
interface IPostUploadRepository {

    /** @param id `сайт:сервис:идПоста`. */
    suspend fun isDone(id: String): Boolean

    suspend fun countForCreator(creatorKey: String): Int

    suspend fun markDone(id: String, creatorKey: String, postId: String, fileCount: Int)

    /** Забывает пост: следующий обход возьмёт его заново. */
    suspend fun forget(id: String)

    /** Забывает автора: следующий обход пройдёт его ленту заново целиком. */
    suspend fun forgetCreator(creatorKey: String)

    suspend fun clear()
}
