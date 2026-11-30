package su.afk.kemonos.pawchive.drive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/** Файл или папка из Drive API. */
@Serializable
data class ApiFile(
    val id: String,
    val name: String = "",
    val mimeType: String = "",
    /** Строкой: так Drive API отдаёт размер. У документов Google размера нет. */
    val size: String? = null,
    val resourceKey: String? = null,
    val shortcutDetails: ApiShortcut? = null,
) {
    val isFolder: Boolean get() = mimeType == FOLDER_MIME

    companion object {
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        const val SHORTCUT_MIME = "application/vnd.google-apps.shortcut"
    }
}

@Serializable
data class ApiShortcut(
    val targetId: String? = null,
    val targetMimeType: String? = null,
    val targetResourceKey: String? = null,
)

@Serializable
private data class ApiFileList(
    val files: List<ApiFile> = emptyList(),
    val nextPageToken: String? = null,
)

/**
 * Drive API с токеном учётной записи: то, что без входа не открывается.
 *
 * Доступ — только чтение (`drive.readonly`). Ссылка, открытая «всем, у кого
 * есть ссылка», тоже читается: файл не обязан лежать в «Моём диске».
 * Папки листаются целиком, страницами по тысяче.
 */
class DriveApi(
    private val client: OkHttpClient,
    private val userAgent: String,
    private val pace: suspend () -> Unit,
    private val hosts: DriveHosts = DriveHosts(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun mediaUrl(file: DriveRef.File): String =
        "${hosts.api}/drive/v3/files/${file.id}?alt=media&supportsAllDrives=true"

    fun exportUrl(doc: DriveRef.Doc): String =
        "${hosts.api}/drive/v3/files/${doc.id}/export?mimeType=" + URLEncoder.encode(doc.type.exportMime, "UTF-8")

    /** Заголовки запроса с токеном; ключ ресурса — отдельным заголовком, как просит Drive API. */
    fun headers(token: String, ref: DriveRef): Map<String, String> = buildMap {
        put("Authorization", "Bearer $token")
        ref.resourceKey?.let { put("X-Goog-Drive-Resource-Keys", "${ref.id}/$it") }
    }

    suspend fun file(ref: DriveRef, token: String): DriveAnswer<ApiFile> {
        val url = "${hosts.api}/drive/v3/files/${ref.id}?supportsAllDrives=true&fields=" +
            URLEncoder.encode(FIELDS, "UTF-8")
        return call(url, token, ref) { body -> json.decodeFromString(ApiFile.serializer(), body) }
    }

    /** Все пункты папки, страница за страницей. */
    suspend fun children(folder: DriveRef, token: String): DriveAnswer<List<ApiFile>> {
        val all = mutableListOf<ApiFile>()
        var pageToken: String? = null
        var pages = 0
        do {
            val query = "'${folder.id}' in parents and trashed = false"
            val url = buildString {
                append("${hosts.api}/drive/v3/files?supportsAllDrives=true&includeItemsFromAllDrives=true&pageSize=1000")
                append("&q=").append(URLEncoder.encode(query, "UTF-8"))
                append("&fields=").append(URLEncoder.encode("nextPageToken,files($FIELDS)", "UTF-8"))
                pageToken?.let { append("&pageToken=").append(URLEncoder.encode(it, "UTF-8")) }
            }
            when (val page = call(url, token, folder) { body -> json.decodeFromString(ApiFileList.serializer(), body) }) {
                is DriveAnswer.Ok -> {
                    all += page.value.files
                    pageToken = page.value.nextPageToken
                }
                else -> return page.notOk()
            }
            pages++
        } while (pageToken != null && pages < MAX_PAGES)
        return DriveAnswer.Ok(all)
    }

    private suspend fun <T> call(url: String, token: String, ref: DriveRef, parse: (String) -> T): DriveAnswer<T> {
        pace()
        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .apply { headers(token, ref).forEach { (name, value) -> header(name, value) } }
                .build()
            val outcome = runCatching {
                client.newCall(request).execute().use { response ->
                    val body = response.body.string()
                    when (val code = response.code) {
                        200 -> runCatching { DriveAnswer.Ok(parse(body)) }.getOrElse { DriveAnswer.Failed(code, "bad json") }
                        else -> errorAnswer(code, body)
                    }
                }
            }
            outcome.getOrElse { DriveAnswer.Failed(0, it.javaClass.simpleName) }
        }
    }

    internal companion object {
        private const val FIELDS = "id,name,mimeType,size,resourceKey,shortcutDetails(targetId,targetMimeType,targetResourceKey)"
        private const val MAX_PAGES = 100

        /** Причина ошибки Drive API: `"reason": "downloadQuotaExceeded"` и т. п. */
        fun reasonOf(body: String): String? =
            Regex(""""reason"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1)

        fun errorAnswer(code: Int, body: String): DriveAnswer<Nothing> {
            val reason = reasonOf(body)
            return when {
                code == 401 -> DriveAnswer.TokenExpired
                code == 404 -> DriveAnswer.NoAccess
                reason == "downloadQuotaExceeded" -> DriveAnswer.Limited
                reason == "rateLimitExceeded" || reason == "userRateLimitExceeded" -> DriveAnswer.Busy(code)
                code == 429 || code >= 500 -> DriveAnswer.Busy(code)
                code == 403 -> DriveAnswer.NoAccess
                else -> DriveAnswer.Failed(code, reason ?: "HTTP $code")
            }
        }
    }
}
