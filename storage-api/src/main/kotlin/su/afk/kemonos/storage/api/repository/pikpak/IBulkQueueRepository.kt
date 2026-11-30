package su.afk.kemonos.storage.api.repository.pikpak

import kotlinx.coroutines.flow.Flow

/** Автор, заявленный на массовую загрузку. */
data class BulkQueueItem(
    val key: String,
    val service: String,
    val creatorId: String,
    val creatorName: String,
    val zipFlat: Boolean,
    val createdAtMs: Long,

    /** Метки, которыми ограничен обход. Пусто — весь автор. */
    val tags: List<String> = emptyList(),
)

/**
 * Очередь авторов, переживающая перезапуск.
 *
 * Раньше она жила только в памяти: система убивала процесс — и заявки
 * пропадали молча, вместе с уже начатой загрузкой.
 */
interface IBulkQueueRepository {

    /** В порядке постановки; первый — тот, что качается сейчас. */
    fun observeAll(): Flow<List<BulkQueueItem>>

    suspend fun all(): List<BulkQueueItem>

    /** @return false, если автор уже стоит в очереди. */
    suspend fun add(item: BulkQueueItem): Boolean

    suspend fun remove(key: String)

    suspend fun clear()
}
