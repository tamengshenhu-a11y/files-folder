package su.afk.kemonos.storage.repository.pikpak

import su.afk.kemonos.storage.api.repository.pikpak.IPostUploadRepository
import su.afk.kemonos.storage.entity.pikpak.PostUploadEntity
import su.afk.kemonos.storage.entity.pikpak.dao.PostUploadDao
import javax.inject.Inject

internal class PostUploadRepository @Inject constructor(
    private val dao: PostUploadDao,
) : IPostUploadRepository {

    override suspend fun isDone(id: String): Boolean = dao.count(id) > 0

    override suspend fun countForCreator(creatorKey: String): Int = dao.countForCreator(creatorKey)

    override suspend fun markDone(id: String, creatorKey: String, postId: String, fileCount: Int) =
        dao.record(
            PostUploadEntity(
                id = id,
                creatorKey = creatorKey,
                postId = postId,
                fileCount = fileCount,
                uploadedAtMs = System.currentTimeMillis(),
            )
        )

    override suspend fun forget(id: String) = dao.forget(id)

    override suspend fun forgetCreator(creatorKey: String) = dao.forgetCreator(creatorKey)

    override suspend fun clear() = dao.clear()
}
