package su.afk.kemonos.storage.api.repository.download

import kotlinx.coroutines.flow.Flow

/**
 * Память о файлах, которых у источника больше нет.
 *
 * Ответ «404» на ссылку вложения — окончательный: пост старый, файл с серверов
 * источника удалён, и завтра он там не появится. Записывать такие ссылки надо
 * затем, чтобы следующая загрузка автора за ними не ходила: иначе каждый заход
 * тратит на них по секунде и заканчивается пустой папкой без единого слова.
 */
interface IDeadSourceFilesRepository {

    /** @param httpCode чем именно источник отказал. */
    suspend fun markDead(url: String, httpCode: Int)

    /** Какие из этих ссылок уже списаны. */
    suspend fun deadAmong(urls: List<String>): Set<String>

    suspend fun count(): Int

    /** Все списанные ссылки: сверять файлы по их сути, а не по точному адресу. */
    suspend fun allUrls(): List<String>

    /** Сколько списано; меняется с каждой новой записью — экраны по нему обновляются. */
    fun observeCount(): Flow<Int>

    /** Забыть всё: на случай, если источник вернул файлы на место. */
    suspend fun clear()
}
