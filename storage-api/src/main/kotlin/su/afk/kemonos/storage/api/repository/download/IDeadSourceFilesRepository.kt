package su.afk.kemonos.storage.api.repository.download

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

    /** Забыть всё: на случай, если источник вернул файлы на место. */
    suspend fun clear()
}
