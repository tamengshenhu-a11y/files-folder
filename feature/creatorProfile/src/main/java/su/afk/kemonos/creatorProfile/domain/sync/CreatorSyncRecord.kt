package su.afk.kemonos.creatorProfile.domain.sync

/**
 * След последней массовой загрузки автора.
 *
 * [newestPostId] — верхний пост ленты на тот момент. Появление другого поста
 * наверху и означает «у автора что-то новое»: даты публикации у источников
 * разного формата и местами пустые, а id сравнивается однозначно.
 */
internal data class CreatorSyncRecord(
    val key: String,
    val service: String,
    val creatorId: String,
    val creatorName: String,
    val newestPostId: String?,
    val uploadedAtMs: Long,
)
