package su.afk.kemonos.pikpak.work

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

/** Один файл поста, как он пришёл с экрана: ссылка плюс подсказка имени. */
internal data class PostSourceFile(
    val url: String,
    val fileName: String?,
)

/**
 * Тяжёлая часть задания: список ссылок и текст поста.
 *
 * Через [androidx.work.Data] это не проходит — там предел в 10 КБ, а пост из
 * трёх десятков вложений с длинными адресами и телом, в котором ищется пароль
 * к архиву, легко его перебирает. Ставя такой пост, приложение падало с
 * IllegalStateException и обход ленты обрывался на середине.
 */
internal data class PostPayload(
    val files: List<PostSourceFile>,
    val postText: String?,
)

/** Файлы заданий: пишутся при постановке, читаются воркером, им же удаляются. */
internal object PostPayloadStore {

    const val DIR = "pikpak_payloads"
    private val gson = Gson()

    fun write(context: Context, postKey: String, payload: PostPayload): String {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val file = File(dir, "${fileNameOf(postKey)}.json")

        file.writeText(gson.toJson(payload))
        return file.absolutePath
    }

    /** null — задание потеряно вместе с кэшем: пост придётся ставить заново. */
    fun read(path: String?): PostPayload? {
        val file = path?.takeIf { it.isNotBlank() }?.let(::File) ?: return null
        if (!file.exists()) return null

        return runCatching {
            gson.fromJson<PostPayload>(
                file.readText(),
                object : TypeToken<PostPayload>() {}.type,
            )
        }.getOrNull()
    }

    fun delete(path: String?) {
        path?.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
    }

    /** Ключ поста содержит двоеточия — в имени файла им не место. */
    private fun fileNameOf(postKey: String): String = postKey.replace(Regex("""[^A-Za-z0-9_-]"""), "_")
}
