package su.afk.kemonos.pawchive.drive

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Почему ссылка ждёт человека. */
@Serializable
enum class PendingReason {
    /** Без входа не открывается, а для автора ничего не решено. */
    NEEDS_ACCOUNT,

    /** Выбранная учётная запись доступа не имеет. */
    NO_ACCESS,

    /** Учётную запись нужно подтвердить на экране (согласие Google). */
    CONFIRM,

    /** Вход Google на этом устройстве или в этой сборке не работает. */
    UNAVAILABLE,
}

/**
 * Ссылка Drive из поста, которую не скачать без решения человека.
 *
 * Хранится вместе с тем, что нужно, чтобы потом положить файлы туда же, куда
 * легли бы сразу: автор, пост, его номер и дата.
 */
@Serializable
data class PendingDriveLink(
    val service: String,
    val creatorId: String,
    val creatorName: String,
    val postId: String,
    val postTitle: String? = null,
    val postPublished: String? = null,
    val postIndex: Int? = null,
    /** [DriveRefText]. */
    val ref: String,
    val reason: PendingReason,
    /** Учётная запись, которую пробовали ([PendingReason.NO_ACCESS], [PendingReason.CONFIRM]). */
    val account: String? = null,
    val addedAtMs: Long = 0L,
) {
    val key: String get() = "$service:$creatorId:$postId:${DriveRefText.decode(ref)?.let(DriveLinks::keyOf) ?: ref}"
    val creatorKey: String get() = creatorKey(service, creatorId)
}

/** Ссылка Drive строкой: `folder:<id>[:<ключ>]`, `file:…`, `open:…`, `doc:<тип>:<id>[:<ключ>]`. */
object DriveRefText {
    fun encode(ref: DriveRef): String = when (ref) {
        is DriveRef.File -> listOfNotNull("file", ref.id, ref.resourceKey)
        is DriveRef.Folder -> listOfNotNull("folder", ref.id, ref.resourceKey)
        is DriveRef.Either -> listOfNotNull("open", ref.id, ref.resourceKey)
        is DriveRef.Doc -> listOfNotNull("doc", ref.type.path, ref.id, ref.resourceKey)
    }.joinToString(":")

    fun decode(text: String): DriveRef? {
        val parts = text.split(':')
        return when (parts.firstOrNull()) {
            "file" -> parts.getOrNull(1)?.let { DriveRef.File(it, parts.getOrNull(2)) }
            "folder" -> parts.getOrNull(1)?.let { DriveRef.Folder(it, parts.getOrNull(2)) }
            "open" -> parts.getOrNull(1)?.let { DriveRef.Either(it, parts.getOrNull(2)) }
            "doc" -> {
                val type = parts.getOrNull(1)?.let(DocType::ofPath) ?: return null
                parts.getOrNull(2)?.let { DriveRef.Doc(type, it, parts.getOrNull(3)) }
            }
            else -> null
        }
    }
}

/**
 * Ссылки, которые ждут решения: какой учётной записью их качать.
 *
 * Очередь работает в фоне и спросить не может — она складывает их сюда, а
 * приложение показывает вопрос, когда его откроют. Файл в filesDir: ссылки
 * переживают и обновление, и перезапуск.
 */
@Singleton
class DrivePendingStore @Inject constructor(
    @param:ApplicationContext context: Context,
) {
    private val file = File(context.filesDir, "paw-drive-pending.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(PendingDriveLink.serializer())
    private val _items = MutableStateFlow(read())
    val items: StateFlow<List<PendingDriveLink>> = _items.asStateFlow()

    fun all(): List<PendingDriveLink> = _items.value

    /** Добавляет новые; та же ссылка того же поста заменяется свежей записью. */
    @Synchronized
    fun add(links: Collection<PendingDriveLink>): Int {
        if (links.isEmpty()) return 0
        val byKey = LinkedHashMap<String, PendingDriveLink>()
        _items.value.forEach { byKey[it.key] = it }
        var added = 0
        links.forEach { link ->
            if (link.key !in byKey) added++
            byKey[link.key] = link
        }
        write(byKey.values.toList())
        return added
    }

    @Synchronized
    fun remove(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val drop = keys.toHashSet()
        write(_items.value.filterNot { it.key in drop })
    }

    @Synchronized
    fun clear() = write(emptyList())

    private fun write(items: List<PendingDriveLink>) {
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(serializer, items))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
        _items.value = items
    }

    private fun read(): List<PendingDriveLink> =
        runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList())
}
