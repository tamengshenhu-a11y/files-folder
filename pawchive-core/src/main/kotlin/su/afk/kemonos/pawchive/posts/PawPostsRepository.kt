package su.afk.kemonos.pawchive.posts

import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.network.auth.AuthCookie
import su.afk.kemonos.network.textInterceptor.HeaderText
import su.afk.kemonos.network.dto.PostUnifiedDto
import su.afk.kemonos.network.dto.PostUnifiedDto.Companion.toDomain
import su.afk.kemonos.utils.DispatcherProvider
import javax.inject.Inject
import javax.inject.Singleton

/** Лента автора на Pawchive. У этого источника посты лежат прямо на `v1/{service}/user/{id}`. */
internal interface PawPostsApi {

    @AuthCookie
    @GET("v1/{service}/user/{id}")
    suspend fun posts(
        @Path("service") service: String,
        @Path("id") id: String,
        @Query("o") offset: Int? = null,
        ): Response<List<PostUnifiedDto>>

    @AuthCookie
    @GET("v1/{service}/user/{id}/post/{postId}/comments")
    suspend fun comments(
        @Path("service") service: String,
        @Path("id") id: String,
        @Path("postId") postId: String,
    ): Response<List<PawCommentDto>>

    /** Пост целиком: в ленте у текста только первые полсотни знаков. */
    @AuthCookie
    @HeaderText
    @GET("v1/{service}/user/{id}/post/{postId}")
    suspend fun post(
        @Path("service") service: String,
        @Path("id") id: String,
        @Path("postId") postId: String,
    ): Response<PostUnifiedDto>

    /** Посты автора, в тексте которых есть [query] (поиск по подстроке). */
    @AuthCookie
    @GET("v1/{service}/user/{id}")
    suspend fun search(
        @Path("service") service: String,
        @Path("id") id: String,
        @Query("q") query: String,
        @Query("o") offset: Int? = null,
    ): Response<List<PostUnifiedDto>>
}

internal data class PawCommentDto(
    val content: String? = null,
    val revisions: List<PawRevisionDto>? = null,
)

internal data class PawRevisionDto(
    val content: String? = null,
)

/**
 * Страницы постов автора.
 *
 * Уже полученная страница остаётся в памяти, поэтому возврат к автору и
 * догрузка не ходят в сеть второй раз. Пауза файловых загрузок сюда не
 * подмешивается: это список, а не скачивание файлов. На 429 и 503 ждём и
 * пробуем страницу ещё раз.
 */
@Singleton
class PawPostsRepository @Inject constructor(
    retrofit: Retrofit,
    private val dispatchers: DispatcherProvider,
) {

    private val api = retrofit.create(PawPostsApi::class.java)
    private val cacheLock = Any()
    private val pages = object : LinkedHashMap<String, List<PostDomain>>(PAGE_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<PostDomain>>?): Boolean =
            size > PAGE_CACHE
    }

    suspend fun page(service: String, creatorId: String, offset: Int, force: Boolean = false): List<PostDomain> =
        withContext(dispatchers.io) {
            val key = cacheKey(service, creatorId, offset)
            if (!force) {
                synchronized(cacheLock) { pages[key] }?.let { return@withContext it }
            }

            val chunk = fetchPage(service, creatorId, offset)
            synchronized(cacheLock) { pages[key] = chunk }
            chunk
        }

    fun invalidate(service: String, creatorId: String) {
        val prefix = "$service/$creatorId/"
        synchronized(cacheLock) {
            pages.keys.filter { it.startsWith(prefix) }.forEach(pages::remove)
        }
    }

    fun clearPages() {
        synchronized(cacheLock) { pages.clear() }
    }

    suspend fun allPosts(service: String, creatorId: String): List<PostDomain> {
        val collected = mutableListOf<PostDomain>()
        val seen = mutableSetOf<String>()
        var offset = 0
        var pageIndex = 0

        while (pageIndex < MAX_PAGES) {
            val chunk = page(service, creatorId, offset)
            if (chunk.isEmpty()) break

            chunk.filter { seen.add(it.id) }.forEach(collected::add)
            if (chunk.size < PAGE_SIZE) break

            offset += PAGE_SIZE
            pageIndex++
        }

        return collected
    }

    /** Ищет один пост: сначала в уже загруженных страницах, потом по сети. */
    suspend fun findPost(service: String, creatorId: String, postId: String): PostDomain? {
        synchronized(cacheLock) {
            pages.entries
                .filter { it.key.startsWith("$service/$creatorId/") }
                .asSequence()
                .flatMap { it.value }
                .firstOrNull { it.id == postId }
                ?.let { return it }
        }

        var offset = 0
        var pageIndex = 0
        while (pageIndex < MAX_PAGES) {
            val chunk = page(service, creatorId, offset)
            chunk.firstOrNull { it.id == postId }?.let { return it }
            if (chunk.size < PAGE_SIZE) return null
            offset += PAGE_SIZE
            pageIndex++
        }
        return null
    }

    /**
     * Текст комментариев поста.
     *
     * Нужен только как источник пароля архива. Ошибка и повторный 429 не
     * останавливают загрузку: комментариев тогда просто нет.
     */
    suspend fun archivePasswordText(service: String, creatorId: String, postId: String): String? =
        withContext(dispatchers.io) {
            runCatching {
                var response = api.comments(service, creatorId, postId)
                val wait = httpBackoffMs(response.code(), response.headers()["Retry-After"])
                if (wait != null) {
                    delay(wait)
                    response = api.comments(service, creatorId, postId)
                }
                if (!response.isSuccessful) return@runCatching null
                response.body().orEmpty()
                    .flatMap { dto -> listOfNotNull(dto.content) + dto.revisions.orEmpty().mapNotNull { it.content } }
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
                    .ifBlank { null }
            }.getOrNull()
        }

    /**
     * Полный текст поста — в нём ссылки Google Drive. Лента отдаёт только начало.
     *
     * @return null — пост не получить (ошибка, 404): ссылок из него тогда нет.
     */
    suspend fun postContent(service: String, creatorId: String, postId: String): String? =
        withContext(dispatchers.io) {
            runCatching {
                var response = api.post(service, creatorId, postId)
                val wait = httpBackoffMs(response.code(), response.headers()["Retry-After"])
                if (wait != null) {
                    delay(wait)
                    response = api.post(service, creatorId, postId)
                }
                if (!response.isSuccessful) return@runCatching null
                response.body()?.content.orEmpty()
            }.getOrNull()
        }

    /**
     * Номера постов автора, в тексте которых есть [query].
     *
     * Поиск по подстроке: по `google.com` находятся ссылки и на drive, и на
     * docs, и на drive.usercontent — за несколько запросов на всю ленту вместо
     * запроса на каждый пост.
     *
     * @return null — поиск не удался.
     */
    suspend fun postIdsContaining(service: String, creatorId: String, query: String): Set<String>? =
        withContext(dispatchers.io) {
            runCatching {
                val ids = LinkedHashSet<String>()
                var offset = 0
                var pageIndex = 0
                while (pageIndex < MAX_PAGES) {
                    var response = api.search(service, creatorId, query, offset.takeIf { it > 0 })
                    val wait = httpBackoffMs(response.code(), response.headers()["Retry-After"])
                    if (wait != null) {
                        delay(wait)
                        response = api.search(service, creatorId, query, offset.takeIf { it > 0 })
                    }
                    if (!response.isSuccessful) return@runCatching null
                    val chunk = response.body().orEmpty()
                    chunk.forEach { ids += it.id }
                    if (chunk.size < PAGE_SIZE) break
                    offset += PAGE_SIZE
                    pageIndex++
                }
                ids
            }.getOrNull()
        }

    private suspend fun fetchPage(service: String, creatorId: String, offset: Int): List<PostDomain> {
        var attempt = 0
        while (true) {
            val response = api.posts(
                service = service,
                id = creatorId,
                offset = offset.takeIf { it > 0 },
            )
            val wait = httpBackoffMs(response.code(), response.headers()["Retry-After"])
            if (wait != null && attempt == 0) {
                attempt++
                delay(wait)
                continue
            }
            if (!response.isSuccessful) error("HTTP ${response.code()}")
            return response.body().orEmpty().map { it.toDomain() }
        }
    }

    private fun cacheKey(service: String, creatorId: String, offset: Int) = "$service/$creatorId/$offset"

    companion object {
        const val PAGE_SIZE = 50
        const val MAX_PAGES = 200
        private const val PAGE_CACHE = 80
    }
}
