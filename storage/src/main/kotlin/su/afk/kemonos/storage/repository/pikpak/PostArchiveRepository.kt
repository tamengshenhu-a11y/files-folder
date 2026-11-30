package su.afk.kemonos.storage.repository.pikpak

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import su.afk.kemonos.storage.api.repository.pikpak.IPostArchiveRepository
import su.afk.kemonos.storage.api.repository.pikpak.PostArchive
import su.afk.kemonos.storage.entity.pikpak.PostArchiveEntity
import su.afk.kemonos.storage.entity.pikpak.dao.PostArchiveDao
import javax.inject.Inject

internal class PostArchiveRepository @Inject constructor(
    private val dao: PostArchiveDao,
) : IPostArchiveRepository {

    override fun observePacked(): Flow<List<PostArchive>> =
        dao.observePacked().map { items -> items.map(::toDomain) }

    override suspend fun needsAnotherTry(postKey: String, revision: Int): Boolean =
        dao.stalePackedCount(postKey, revision) > 0

    override suspend fun ofPost(postKey: String): List<PostArchive> =
        dao.ofPost(postKey).map(::toDomain)

    override suspend fun packedCount(): Int = dao.packedCount()

    override suspend fun record(items: List<PostArchive>) {
        if (items.isEmpty()) return
        dao.record(items.map(::toEntity))
    }

    override suspend fun forgetPost(postKey: String) = dao.forgetPost(postKey)

    override suspend fun clear() = dao.clear()

    private fun toDomain(e: PostArchiveEntity) = PostArchive(
        postKey = e.postKey,
        archiveName = e.archiveName,
        creatorName = e.creatorName,
        postId = e.postId,
        postTitle = e.postTitle,
        unpacked = e.unpacked,
        candidates = e.candidates,
        unpackRevision = e.unpackRevision,
        recordedAtMs = e.recordedAtMs,
        entryCount = e.entryCount,
    )

    private fun toEntity(a: PostArchive) = PostArchiveEntity(
        postKey = a.postKey,
        archiveName = a.archiveName,
        creatorName = a.creatorName,
        postId = a.postId,
        postTitle = a.postTitle,
        unpacked = a.unpacked,
        candidates = a.candidates,
        unpackRevision = a.unpackRevision,
        recordedAtMs = a.recordedAtMs,
        entryCount = a.entryCount,
    )
}
