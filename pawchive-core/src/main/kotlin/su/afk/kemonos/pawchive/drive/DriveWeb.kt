package su.afk.kemonos.pawchive.drive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.net.URLDecoder
import java.net.URLEncoder

/** Адреса Google: в тестах — локальный сервер. */
data class DriveHosts(
    val drive: String = "https://drive.google.com",
    val usercontent: String = "https://drive.usercontent.google.com",
    val docs: String = "https://docs.google.com",
    val api: String = "https://www.googleapis.com",
) {
    companion object {
        /** Сюда Google перенаправляет, когда файл открывается только после входа. */
        const val SIGN_IN_HOST = "accounts.google.com"
    }
}

/** Что ответил Drive. */
sealed interface DriveAnswer<out T> {
    data class Ok<T>(val value: T) : DriveAnswer<T>

    /** Без входа не открывается: файл или папка не общедоступны. */
    data object NeedsAccount : DriveAnswer<Nothing>

    /** 404: удалён или ссылка с ошибкой. */
    data object Gone : DriveAnswer<Nothing>

    /** Лимит скачиваний файла исчерпан («слишком много людей скачали»): позже получится. */
    data object Limited : DriveAnswer<Nothing>

    /** Сервер просит подождать (429, 5xx). */
    data class Busy(val code: Int) : DriveAnswer<Nothing>

    /** У учётной записи нет доступа (Drive API: 404 или 403). */
    data object NoAccess : DriveAnswer<Nothing>

    /** Токен учётной записи истёк: нужен новый. */
    data object TokenExpired : DriveAnswer<Nothing>

    data class Failed(val code: Int, val note: String) : DriveAnswer<Nothing>
}

/** Неудачный ответ — тем же объектом под другим типом: у неудач значения нет. */
@Suppress("UNCHECKED_CAST")
internal fun <T> DriveAnswer<*>.notOk(): DriveAnswer<T> {
    check(this !is DriveAnswer.Ok<*>) { "an answer with a value cannot change its type" }
    return this as DriveAnswer<T>
}

data class DriveFileInfo(val name: String?, val size: Long?)

/** Пункт папки: файл, папка или документ, и его имя в Drive. */
data class DriveEntry(val ref: DriveRef, val name: String)

data class DriveFolderPage(val title: String?, val entries: List<DriveEntry>)

/**
 * Публичные ссылки Drive — без входа.
 *
 * Файл: `drive.usercontent.google.com/download?…&confirm=t` — с `confirm=t`
 * Google сразу отдаёт и большой файл, который не может проверить на вирусы,
 * без промежуточной страницы с формой (её всё равно разбираем, если придёт).
 * Имя и размер — из заголовков ответа на запрос с начала файла; само тело не читается.
 *
 * Папка: `drive.google.com/embeddedfolderview?id=` — простой HTML со всеми
 * пунктами (обычная страница папки показывает без JavaScript только 50).
 *
 * Перенаправления не выполняются сами: перенаправление на страницу входа
 * Google и значит «нужна учётная запись». Ответы — на английском
 * (`Accept-Language: en`), чтобы страницу «лимит исчерпан» узнавать по тексту.
 *
 * @param pace очередь запросов: к Google — так же размеренно, как к источнику.
 */
class DriveWeb(
    client: OkHttpClient,
    private val userAgent: String,
    private val pace: suspend () -> Unit,
    private val hosts: DriveHosts = DriveHosts(),
) {
    private val client: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun downloadUrl(file: DriveRef.File): String =
        "${hosts.usercontent}/download?id=${file.id}&export=download&confirm=t" +
            (file.resourceKey?.let { "&resourcekey=$it" } ?: "")

    fun exportUrl(doc: DriveRef.Doc): String =
        "${hosts.docs}/${doc.type.path}/d/${doc.id}/export?format=${doc.type.exportFormat}" +
            (doc.resourceKey?.let { "&resourcekey=$it" } ?: "")

    private fun folderUrl(folder: DriveRef.Folder): String =
        "${hosts.drive}/embeddedfolderview?id=${folder.id}" +
            (folder.resourceKey?.let { "&resourcekey=$it" } ?: "")

    private fun viewUrl(file: DriveRef.File): String =
        "${hosts.drive}/file/d/${file.id}/view" + (file.resourceKey?.let { "?resourcekey=$it" } ?: "")

    suspend fun probeFile(file: DriveRef.File): DriveAnswer<DriveFileInfo> = probe(downloadUrl(file))

    suspend fun probeDoc(doc: DriveRef.Doc): DriveAnswer<DriveFileInfo> = probe(exportUrl(doc))

    /**
     * Имя файла со страницы просмотра («имя - Google Drive»), когда сам файл
     * не отдают: исчерпан лимит, а в списке загрузок он должен стоять под своим именем.
     */
    suspend fun nameFromPage(file: DriveRef.File): String? {
        val (code, _, body) = get(viewUrl(file), range = false) ?: return null
        if (code != 200) return null
        return titleOf(body)?.substringBeforeLast(" - Google")?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun listFolder(folder: DriveRef.Folder): DriveAnswer<DriveFolderPage> {
        val (code, response, body) = get(folderUrl(folder), range = false) ?: return DriveAnswer.Failed(0, "no response")
        return when {
            code in 300..399 -> if (redirectsToSignIn(response)) DriveAnswer.NeedsAccount else DriveAnswer.Failed(code, "redirect")
            code == 200 -> parseFolder(body)?.let { DriveAnswer.Ok(it) }
                ?: if (isSignInPage(body)) DriveAnswer.NeedsAccount else DriveAnswer.Failed(code, titleOf(body).orEmpty())
            else -> answerFor(code)
        }
    }

    /** Начало файла: доступен ли, как называется и сколько весит. */
    private suspend fun probe(start: String): DriveAnswer<DriveFileInfo> {
        var url = start
        repeat(MAX_HOPS) {
            val (code, response, body) = get(url, range = true) ?: return DriveAnswer.Failed(0, "no response")
            when {
                code in 300..399 -> {
                    if (redirectsToSignIn(response)) return DriveAnswer.NeedsAccount
                    url = response.header("Location")?.let { response.request.url.resolve(it)?.toString() }
                        ?: return DriveAnswer.Failed(code, "redirect without location")
                }
                code == 200 || code == 206 -> {
                    /** Файл — и настоящий HTML-файл тоже: он приходит вложением. */
                    if (!response.isHtml() || response.isAttachment()) {
                        return DriveAnswer.Ok(
                            DriveFileInfo(
                                name = fileNameOf(response.header("Content-Disposition")),
                                size = totalSizeOf(response),
                            )
                        )
                    }
                    /** Предупреждение о проверке на вирусы: форма ведёт к самому файлу. */
                    downloadFormUrl(body)?.let { next ->
                        url = next
                        return@repeat
                    }
                    return when {
                        isLimitPage(body) -> DriveAnswer.Limited
                        isSignInPage(body) -> DriveAnswer.NeedsAccount
                        else -> DriveAnswer.Failed(code, titleOf(body).orEmpty())
                    }
                }
                /** Пустой файл: байта с начала у него нет. Имя тогда — со страницы просмотра. */
                code == 416 -> return DriveAnswer.Ok(DriveFileInfo(name = null, size = 0L))
                else -> return answerFor(code)
            }
        }
        return DriveAnswer.Failed(0, "too many redirects")
    }

    private fun answerFor(code: Int): DriveAnswer<Nothing> = when (code) {
        401, 403 -> DriveAnswer.NeedsAccount
        404, 410 -> DriveAnswer.Gone
        429, in 500..599 -> DriveAnswer.Busy(code)
        else -> DriveAnswer.Failed(code, "HTTP $code")
    }

    /**
     * @return код, сам ответ (уже закрытый) и текст, если это HTML; тело файла не читается.
     */
    private suspend fun get(url: String, range: Boolean): Triple<Int, Response, String>? {
        pace()
        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept-Language", "en")
                .header("Accept-Encoding", "identity")
                /**
                 * Открытый диапазон, а не один байт: страницу «лимит скачиваний
                 * исчерпан» Google показывает только запросу файла целиком, а
                 * на `bytes=0-0` отвечает байтом (проверено 2026-11-30). Тело файла не читается.
                 */
                .apply { if (range) header("Range", "bytes=0-") }
                .build()
            runCatching {
                client.newCall(request).execute().use { response ->
                    val body = if (response.isHtml() && !response.isAttachment()) response.peekBody(MAX_PAGE_BYTES).string() else ""
                    Triple(response.code, response, body)
                }
            }.getOrNull()
        }
    }

    private fun redirectsToSignIn(response: Response): Boolean {
        val location = response.header("Location") ?: return false
        val target = response.request.url.resolve(location) ?: return false
        return target.host.equals(DriveHosts.SIGN_IN_HOST, ignoreCase = true)
    }

    internal companion object {
        private const val MAX_HOPS = 4
        private const val MAX_PAGE_BYTES = 2L * 1024 * 1024

        private fun Response.isHtml(): Boolean =
            header("Content-Type")?.substringBefore(';')?.trim()?.equals("text/html", ignoreCase = true) == true

        private fun Response.isAttachment(): Boolean =
            header("Content-Disposition")?.trim()?.startsWith("attachment", ignoreCase = true) == true

        private fun totalSizeOf(response: Response): Long? {
            val range = response.header("Content-Range")?.substringAfter('/', "")?.trim()?.toLongOrNull()
            return range ?: response.header("Content-Length")?.toLongOrNull()?.takeIf { response.code == 200 }
        }

        /** `filename*=UTF-8''…` важнее `filename="…"`: в нём не-ASCII имена без потерь. */
        fun fileNameOf(disposition: String?): String? {
            if (disposition.isNullOrBlank()) return null
            Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)""").find(disposition)?.let { m ->
                runCatching { URLDecoder.decode(m.groupValues[1].trim().trim('"'), "UTF-8") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }?.let { return it }
            }
            Regex("""filename\s*=\s*"([^"]*)"""").find(disposition)?.let { return it.groupValues[1].takeIf { n -> n.isNotBlank() } }
            return Regex("""filename\s*=\s*([^;]+)""").find(disposition)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
        }

        fun titleOf(html: String): String? =
            Regex("""<title>(.*?)</title>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(html)?.groupValues?.get(1)?.let(::unescapeHtml)?.trim()

        /** Форма «всё равно скачать» со страницы предупреждения о вирусах. */
        fun downloadFormUrl(html: String): String? {
            val form = Regex("""<form[^>]*id="download-form"[^>]*>(.*?)</form>""", RegexOption.DOT_MATCHES_ALL).find(html)
                ?: return null
            val action = Regex("""action="([^"]+)"""").find(form.value)?.groupValues?.get(1)?.let(::unescapeHtml)
                ?: return null
            val inputs = Regex("""<input[^>]*>""").findAll(form.groupValues[1]).mapNotNull { input ->
                val tag = input.value
                val name = Regex("""name="([^"]+)"""").find(tag)?.groupValues?.get(1) ?: return@mapNotNull null
                val value = Regex("""value="([^"]*)"""").find(tag)?.groupValues?.get(1)?.let(::unescapeHtml).orEmpty()
                name to value
            }.toList()
            if (inputs.isEmpty()) return null
            val base = action.toHttpUrlOrNull() ?: return null
            val query = inputs.joinToString("&") { (n, v) -> URLEncoder.encode(n, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }
            return base.newBuilder().encodedQuery(query).build().toString()
        }

        /** Страница «лимит скачиваний исчерпан» — у старого и нового адреса скачивания текст разный. */
        fun isLimitPage(html: String): Boolean {
            val text = html.lowercase()
            return "quota exceeded" in text ||
                "too many users have viewed or downloaded" in text ||
                "can't view or download this file at this time" in text ||
                "can&#39;t view or download this file at this time" in text ||
                "cannot view or download this file at this time" in text
        }

        fun isSignInPage(html: String): Boolean {
            val text = html.lowercase()
            return "accounts.google.com/servicelogin" in text ||
                "accounts.google.com/v3/signin" in text ||
                (titleOf(html)?.lowercase()?.contains("sign in") == true)
        }

        /**
         * Пункты `embeddedfolderview`. null — это не страница папки.
         *
         * Пункт — `<div class="flip-entry" id="entry-…">`; ссылка внутри
         * говорит, папка это, файл или документ (и несёт ключ ресурса), а
         * `flip-entry-title` — имя.
         */
        fun parseFolder(html: String): DriveFolderPage? {
            if ("flip-entries" !in html && "flip-contents" !in html) return null
            val title = titleOf(html)
            val chunks = html.split("""<div class="flip-entry" id="entry-""").drop(1)
            val entries = chunks.mapNotNull { chunk ->
                val href = Regex("""<a href="([^"]+)"""").find(chunk)?.groupValues?.get(1)?.let(::unescapeHtml)
                    ?: return@mapNotNull null
                val name = Regex("""<div class="flip-entry-title">(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
                    .find(chunk)?.groupValues?.get(1)?.let(::unescapeHtml)?.trim()
                    ?: return@mapNotNull null
                val ref = DriveLinks.parse(href) ?: return@mapNotNull null
                DriveEntry(ref = if (ref is DriveRef.Either) DriveRef.File(ref.id, ref.resourceKey) else ref, name = name)
            }
            return DriveFolderPage(title = title, entries = entries)
        }

        fun unescapeHtml(text: String): String =
            text.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#x27;", "'")
                .replace(Regex("""&#(\d+);""")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
                .replace(Regex("""&#x([0-9a-fA-F]+);""")) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
                .replace("&amp;", "&")
    }
}
