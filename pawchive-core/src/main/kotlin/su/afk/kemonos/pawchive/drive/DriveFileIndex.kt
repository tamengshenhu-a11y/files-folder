package su.afk.kemonos.pawchive.drive

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Какие файлы Drive нашлись у поста — ключи [su.afk.kemonos.pawchive.download.FileIdentity].
 *
 * Список постов отмечает «скачано x из y» по файлам самого поста. Файлы по
 * ссылкам Drive в нём не видны, пока пост не прочитан целиком, и без этой
 * записи пост, у которого Drive не скачался, выглядел скачанным полностью.
 * Пишет очередь, когда разбирает ссылки.
 */
@Singleton
class DriveFileIndex @Inject constructor(
    @param:ApplicationContext context: Context,
) {
    private val file = File(context.filesDir, "paw-drive-files.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
    private val byPost: MutableMap<String, Set<String>> by lazy {
        runCatching { json.decodeFromString(serializer, file.readText()) }
            .getOrDefault(emptyMap())
            .mapValuesTo(HashMap()) { it.value.toSet() }
    }

    private val _version = MutableStateFlow(0)

    /** Растёт с каждой записью: списки постов по нему пересчитывают отметки. */
    val version: StateFlow<Int> = _version.asStateFlow()

    @Synchronized
    fun keysFor(service: String, creatorId: String, postId: String): Set<String> =
        byPost[postKey(service, creatorId, postId)].orEmpty()

    /** Файлы Drive этих постов — взамен прежних: папку по ссылке могли пополнить. */
    @Synchronized
    fun record(found: Map<String, Set<String>>) {
        if (found.isEmpty()) return
        found.forEach { (post, keys) -> byPost[post] = keys }
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(serializer, byPost.mapValues { it.value.toList() }))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
        _version.value = _version.value + 1
    }

    companion object {
        fun postKey(service: String, creatorId: String, postId: String): String = "$service:$creatorId:$postId"
    }
}
