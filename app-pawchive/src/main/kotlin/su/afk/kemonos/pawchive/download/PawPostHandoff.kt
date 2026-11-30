package su.afk.kemonos.pawchive.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import su.afk.kemonos.domain.models.PostDomain
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Отдаёт воркеру пост, который пользователь уже открыл в списке.
 *
 * Иначе одна загрузка поста заново листала бы всю ленту автора.
 */
@Singleton
class PawPostHandoff @Inject constructor(
    @param:ApplicationContext context: Context,
) {
    private val dir = File(context.cacheDir, "paw-post-handoff").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }

    fun save(post: PostDomain): String {
        val file = File(dir, "${post.service}-${post.userId}-${post.id}.json")
        file.writeText(json.encodeToString(post))
        return file.absolutePath
    }

    fun read(path: String): PostDomain? = runCatching {
        json.decodeFromString<PostDomain>(File(path).readText())
    }.getOrNull()
}
