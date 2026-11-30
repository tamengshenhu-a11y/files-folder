package su.afk.kemonos.lite.candidates

import kotlinx.coroutines.withContext
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.network.dto.PostUnifiedDto
import su.afk.kemonos.network.dto.PostUnifiedDto.Companion.toDomain
import su.afk.kemonos.preferences.domainResolver.IDomainResolver
import su.afk.kemonos.preferences.domainResolver.mediaUrlSchemeByService
import su.afk.kemonos.preferences.domainResolver.selectedSiteByService
import su.afk.kemonos.utils.DispatcherProvider
import su.afk.kemonos.utils.download.DownloadFileName
import su.afk.kemonos.utils.net.SourceRequestPacer
import su.afk.kemonos.utils.url.buildContentUrl
import javax.inject.Inject
import javax.inject.Singleton

/** Лента автора. Путь у зеркал разный, а разбор один. */
internal interface LitePostsApi {

    @GET("v1/{service}/user/{id}/posts")
    suspend fun posts(
        @Path("service") service: String,
        @Path("id") id: String,
        @Query("o") offset: Int? = null,
    ): Response<List<PostUnifiedDto>>

    @GET("v1/{service}/user/{id}")
    suspend fun postsFlat(
        @Path("service") service: String,
        @Path("id") id: String,
        @Query("o") offset: Int? = null,
    ): Response<List<PostUnifiedDto>>
}

/**
 * Собирает все файлы автора в один список.
 *
 * Лента отдаёт вложения прямо в списке постов, поэтому открывать каждый пост
 * незачем — это и запросов меньше, и держателю файловых серверов спокойнее.
 */
@Singleton
class LiteCandidatesRepository @Inject constructor(
    retrofit: Retrofit,
    private val domainResolver: IDomainResolver,
    private val dispatchers: DispatcherProvider,
) {

    private val api = retrofit.create(LitePostsApi::class.java)

    suspend fun candidatesOf(service: String, creatorId: String): List<DownloadCandidate> =
        withContext(dispatchers.io) {
            val posts = allPosts(service, creatorId)

            val fallbackBaseUrl = domainResolver.fileBaseUrlByService(service)
            val scheme = domainResolver.mediaUrlSchemeByService(service)

            /**
             * Номер поста считается от старого к новому — так же, как в основном
             * приложении. Иначе один и тот же файл получил бы разные имена в
             * зависимости от того, какой сборкой его забрали.
             */
            posts.asReversed().flatMapIndexed { postIndex, post ->
                post.candidates(
                    postIndex = postIndex + 1,
                    fallbackBaseUrl = fallbackBaseUrl,
                    scheme = scheme,
                )
            }
        }

    private suspend fun allPosts(service: String, creatorId: String): List<PostDomain> {
        val site = domainResolver.selectedSiteByService(service)
        val collected = mutableListOf<PostDomain>()
        val seen = mutableSetOf<String>()

        var offset = 0
        var page = 0

        while (page < MAX_PAGES) {
            /** Держатель серверов просил не чаще одного запроса в секунду. */
            SourceRequestPacer.awaitTurn()

            val response = if (site == SelectedSite.P) {
                api.postsFlat(service = service, id = creatorId, offset = offset.takeIf { it > 0 })
            } else {
                api.posts(service = service, id = creatorId, offset = offset.takeIf { it > 0 })
            }

            val chunk = response.body().orEmpty().map { it.toDomain() }
            if (chunk.isEmpty()) break

            chunk.filter { seen.add(it.id) }.forEach(collected::add)

            if (chunk.size < PAGE_SIZE) break

            offset += PAGE_SIZE
            page++
        }

        return collected
    }

    private fun PostDomain.candidates(
        postIndex: Int,
        fallbackBaseUrl: String,
        scheme: su.afk.kemonos.domain.MediaUrlScheme,
    ): List<DownloadCandidate> {
        val attachments = buildList {
            /** У части зеркал обложки нет среди вложений — дубли снимаются ниже. */
            file?.let { add(AttachmentDomain(server = null, path = it.path, name = it.name)) }
            addAll(this@candidates.attachments)
        }

        return attachments.asSequence()
            .filter { it.path.isNotBlank() }
            .map { it to it.buildContentUrl(scheme = scheme, fallbackBaseUrl = fallbackBaseUrl) }
            .filter { (_, url) -> url.isNotBlank() }
            .distinctBy { (_, url) -> url.substringBefore('?') }
            .toList()
            .mapIndexed { index, (attachment, url) ->
                DownloadCandidate(
                    url = url,
                    sourceName = attachment.name,
                    fileName = DownloadFileName.build(
                        postIndex = postIndex,
                        published = published ?: added,
                        title = title,
                        fileIndex = index + 1,
                        originalName = attachment.name,
                        url = url,
                    ),
                    kind = CandidateKind.of(attachment.name, url),
                    postId = id,
                    postTitle = title,
                    postPublished = published ?: added,
                    postIndex = postIndex,
                    fileIndex = index + 1,
                )
            }
    }

    private companion object {
        const val PAGE_SIZE = 50
        const val MAX_PAGES = 200
    }
}
