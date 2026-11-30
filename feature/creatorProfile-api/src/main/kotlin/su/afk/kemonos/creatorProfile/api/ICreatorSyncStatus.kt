package su.afk.kemonos.creatorProfile.api

import kotlinx.coroutines.flow.Flow

/** Когда автора в последний раз выгружали целиком. */
data class CreatorSyncStatus(
    val service: String,
    val creatorId: String,
    val downloadedAtMs: Long,
)

/**
 * Что уже скачано — для списков авторов.
 *
 * Списки живут в других модулях, и хранилище синхронизации им знать незачем:
 * им нужен только ответ «этого автора качали, и вот когда».
 */
interface ICreatorSyncStatus {

    /** Ключ — `service:creatorId`. */
    val statuses: Flow<Map<String, CreatorSyncStatus>>

    companion object {
        fun keyOf(service: String, creatorId: String): String = "$service:$creatorId"
    }
}
