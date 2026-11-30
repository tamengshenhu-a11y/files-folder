package su.afk.kemonos.pikpak.domain.path

import su.afk.kemonos.pikpak.api.PikPakFolderName
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import java.security.MessageDigest

/**
 * Имена папок и файлов для облака и для «Загрузок».
 *
 * Правила совпадают с теми, что уже применяет загрузчик приложения: одна и та
 * же папка не должна называться по-разному на устройстве и в PikPak.
 */
internal object PikPakPaths {

    private const val MAX_CREATOR_LEN = 50
    private const val MAX_SITE_LEN = 40
    private const val MAX_TITLE_LEN = 32
    private const val MAX_FILE_NAME_LEN = 120

    private val FORBIDDEN = Regex("""[\\/:*?"<>|]""")

    /**
     * "Kemonos/Автор" либо "Kemonos", если разбиение выключено.
     *
     * Ни папки сайта, ни папки поста: все файлы автора лежат рядом, и
     * повторная выгрузка того же файла упирается в уже существующее имя —
     * на этом построена проверка дублей перед скачиванием.
     *
     * Тот же путь используется и внутри «Загрузок»: одна и та же папка не должна
     * называться по-разному на устройстве и в облаке.
     */
    fun remotePath(
        remoteRoot: String,
        groupByCreator: Boolean,
        creatorName: String?,
    ): String {
        val root = sanitizeSegment(remoteRoot, MAX_CREATOR_LEN).ifBlank { "Kemonos" }
        if (!groupByCreator) return root

        /** Те же правила, по которым списки авторов ищут папку в облаке. */
        val creator = PikPakFolderName.of(creatorName).ifBlank { "creator" }

        return "$root/$creator"
    }

    /**
     * Имя файла: сначала переданное, затем `?f=` из ссылки, затем последний
     * сегмент пути. Расширение важно — по нему определяется mime-тип.
     */
    fun fileName(url: String, suggested: String?): String {
        suggested?.takeIf { it.isNotBlank() }?.let { return sanitizeFileName(it) }

        val uri = runCatching { url.toUri() }.getOrNull()
        uri?.getQueryParameter("f")?.takeIf { it.isNotBlank() }
            ?.let { return sanitizeFileName(it) }

        val lastSegment = uri?.lastPathSegment?.takeIf { it.isNotBlank() }
        return sanitizeFileName(lastSegment ?: "download")
    }

    fun mimeTypeOf(fileName: String): String? {
        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
        if (extension.isBlank()) return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
    }

    /**
     * Ключ задачи. Ссылка входит в хэш целиком: у части источников одно и то же
     * имя файла встречается в разных постах.
     */
    fun transferId(siteSlug: String, service: String, postId: String, url: String): String =
        "$siteSlug:$service:$postId:${sha1Hex(url)}"

    private fun sanitizeSegment(source: String, maxLen: Int): String =
        source.replace(FORBIDDEN, "_")
            .replace(Regex("""[.…]+"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(maxLen)
            .trim()

    private fun sanitizeFileName(source: String): String =
        source.replace(FORBIDDEN, "_")
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .take(MAX_FILE_NAME_LEN)
            .ifBlank { "download" }

    private fun sha1Hex(source: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(source.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte) }
}
