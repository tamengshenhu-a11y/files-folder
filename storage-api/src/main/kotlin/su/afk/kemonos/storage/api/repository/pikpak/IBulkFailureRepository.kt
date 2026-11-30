package su.afk.kemonos.storage.api.repository.pikpak

import kotlinx.coroutines.flow.Flow

/**
 * Пост, из которого не удалось забрать ни одного файла.
 *
 * @param reason почему: текст исключения, как его увидел воркер.
 * @param permanent источник ответил «нет такого файла»: повтор не поможет.
 */
data class BulkFailure(
    val id: String,
    val service: String,
    val creatorName: String,
    val postId: String,
    val postTitle: String,
    val reason: String,
    val permanent: Boolean,
    val failedAtMs: Long,
)

/**
 * Список постов, которые не доехали.
 *
 * Без него пропажа видна только в логе: очередь переносов о таком посте не
 * знает — до неё он просто не дошёл.
 */
interface IBulkFailureRepository {

    fun observeAll(): Flow<List<BulkFailure>>

    suspend fun record(failure: BulkFailure)

    /**
     * Источник недавно отвечал, что файлов этого поста нет.
     *
     * Именно недавно. У этого источника 404 — не приговор: во время перебоев
     * он отвечал так про файлы, которые на месте, и целые авторы уходили в
     * этот список навсегда. Приговор поэтому протухает, и пост однажды
     * спрашивают заново; если файлов и правда нет, запись обновится.
     *
     * @param id тот же ключ, что у записи о неудаче: `сайт:сервис:идПоста`.
     */
    suspend fun isPermanent(id: String): Boolean

    /** Забывает всё, что помнилось о постах автора. */
    suspend fun forgetCreator(service: String, creatorName: String)

    suspend fun forget(id: String)

    suspend fun clear()
}
