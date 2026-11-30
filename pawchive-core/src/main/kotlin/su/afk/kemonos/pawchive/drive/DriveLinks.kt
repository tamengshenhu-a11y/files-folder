package su.afk.kemonos.pawchive.drive

import java.net.URLDecoder
import java.net.URLEncoder

/** На что указывает ссылка Google Drive. */
sealed interface DriveRef {
    val id: String

    /** Ключ ресурса (`resourcekey=`): старые ссылки без него с 2021 года не открываются. */
    val resourceKey: String?

    data class File(override val id: String, override val resourceKey: String? = null) : DriveRef

    data class Folder(override val id: String, override val resourceKey: String? = null) : DriveRef

    /** Документ, таблица или презентация Google: качается выгрузкой в обычный файл. */
    data class Doc(val type: DocType, override val id: String, override val resourceKey: String? = null) : DriveRef

    /** `open?id=` — то ли файл, то ли папка: выясняется запросом. */
    data class Either(override val id: String, override val resourceKey: String? = null) : DriveRef
}

/**
 * Документы Google в Drive — не файлы: их выгружают в обычный формат.
 * Текст и слайды — в PDF (откроется на телефоне), таблица — в xlsx.
 */
enum class DocType(val path: String, val exportFormat: String, val exportMime: String) {
    DOCUMENT("document", "pdf", "application/pdf"),
    SPREADSHEET("spreadsheets", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    PRESENTATION("presentation", "pdf", "application/pdf");

    val extension: String get() = exportFormat

    companion object {
        fun ofPath(path: String): DocType? = entries.firstOrNull { it.path == path }

        /** Тип документа Google по mimeType из Drive API. */
        fun ofGoogleMime(mime: String?): DocType? = when (mime) {
            "application/vnd.google-apps.document" -> DOCUMENT
            "application/vnd.google-apps.spreadsheet" -> SPREADSHEET
            "application/vnd.google-apps.presentation" -> PRESENTATION
            else -> null
        }
    }
}

/**
 * Ссылки Google Drive в тексте поста.
 *
 * Пост приходит HTML-ом: ссылка бывает и в `href`, и просто текстом, с
 * `&amp;` вместо `&`, а изредка — закодированной внутри переходника
 * (`google.com/url?q=https%3A%2F%2Fdrive.google.com…`). Повторы одной и той
 * же ссылки (в `href` и в тексте ссылки) отдаются один раз.
 */
object DriveLinks {

    private const val ID = """[A-Za-z0-9_-]{10,}"""

    private val URL = Regex(
        """(?:https?://)?(?:drive\.google\.com|docs\.google\.com|drive\.usercontent\.google\.com)/[^\s"'<>\\)\]]+""",
        RegexOption.IGNORE_CASE,
    )

    /** Ссылка, закодированная в параметре переходника. */
    private val ENCODED = Regex(
        """https?%3A%2F%2F(?:drive|docs)\.google\.com%2F[^\s"'<>&]+""",
        RegexOption.IGNORE_CASE,
    )

    private val FILE = Regex("""/file/(?:u/\d+/)?d/($ID)""")
    private val FOLDER = Regex("""/drive/(?:u/\d+/)?(?:mobile/)?folders/($ID)""")
    private val FOLDER_VIEW = Regex("""/(?:embedded)?folderview\?(?:[^#]*&)?id=($ID)""")
    private val DOC = Regex("""docs\.google\.com/(?:a/[^/]+/)?(document|spreadsheets|presentation)/(?:u/\d+/)?d/($ID)""", RegexOption.IGNORE_CASE)
    private val QUERY_ID = Regex("""[?&]id=($ID)""")
    private val RESOURCE_KEY = Regex("""[?&]resourcekey=([A-Za-z0-9_-]+)""")

    fun find(text: String?): List<DriveRef> {
        if (text.isNullOrBlank()) return emptyList()
        val plain = unescape(text)
        val decoded = ENCODED.findAll(plain)
            .mapNotNull { runCatching { URLDecoder.decode(it.value, "UTF-8") }.getOrNull() }
            .joinToString("\n")
        val found = LinkedHashMap<String, DriveRef>()
        URL.findAll(plain + "\n" + decoded).forEach { match ->
            val ref = parse(match.value) ?: return@forEach
            val key = keyOf(ref)
            /** Та же ссылка с ключом ресурса и без: оставляем ту, где он есть. */
            val before = found[key]
            if (before == null || (before.resourceKey == null && ref.resourceKey != null)) found[key] = ref
        }
        return found.values.toList()
    }

    /** Одна ссылка; null — это не файл, не папка и не документ Drive. */
    fun parse(url: String): DriveRef? {
        val link = unescape(url).trim()
        val lower = link.lowercase()
        val key = RESOURCE_KEY.find(link)?.groupValues?.get(1)
        DOC.find(link)?.let { m ->
            val type = DocType.ofPath(m.groupValues[1].lowercase()) ?: return null
            return DriveRef.Doc(type, m.groupValues[2], key)
        }
        FILE.find(link)?.let { return DriveRef.File(it.groupValues[1], key) }
        FOLDER.find(link)?.let { return DriveRef.Folder(it.groupValues[1], key) }
        FOLDER_VIEW.find(link)?.let { return DriveRef.Folder(it.groupValues[1], key) }
        val queryId = QUERY_ID.find(link)?.groupValues?.get(1) ?: return null
        return when {
            "/open?" in lower -> DriveRef.Either(queryId, key)
            "/uc?" in lower || "drive.usercontent.google.com" in lower -> DriveRef.File(queryId, key)
            else -> null
        }
    }

    /** Одна и та же цель — один ключ, как бы ни была записана ссылка. */
    fun keyOf(ref: DriveRef): String = when (ref) {
        is DriveRef.File, is DriveRef.Either -> "file:${ref.id}"
        is DriveRef.Folder -> "folder:${ref.id}"
        is DriveRef.Doc -> "doc:${ref.id}"
    }

    private fun unescape(text: String): String =
        text.replace("&amp;", "&")
            .replace("&#38;", "&")
            .replace("&#x26;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
}

/**
 * Ссылка загрузки файла Drive: `gdrive://file/<id>` или `gdrive://doc/<тип>/<id>`.
 *
 * Путь — имя загрузки (отметка «уже скачано», повторы в очереди сравниваются
 * без `?…`), а в параметрах — ключ ресурса и учётная запись, через которую
 * качать. Без учётной записи файл берётся по публичной ссылке.
 */
data class DriveUri(
    val target: DriveRef,
    val account: String? = null,
) {
    init {
        require(target is DriveRef.File || target is DriveRef.Doc) { "only files and documents are downloaded" }
    }

    fun encode(): String = buildString {
        append(SCHEME)
        when (target) {
            is DriveRef.Doc -> append("doc/").append(target.type.path).append('/').append(target.id)
            else -> append("file/").append(target.id)
        }
        val params = listOfNotNull(
            target.resourceKey?.let { "rk=$it" },
            account?.let { "acct=" + URLEncoder.encode(it, "UTF-8") },
        )
        if (params.isNotEmpty()) append('?').append(params.joinToString("&"))
    }

    /** Страница файла в браузере: её адрес показывает список загрузок. */
    fun webUrl(): String = when (target) {
        is DriveRef.Doc -> "https://docs.google.com/${target.type.path}/d/${target.id}/edit"
        else -> "https://drive.google.com/file/d/${target.id}/view"
    } + (target.resourceKey?.let { "?resourcekey=$it" } ?: "")

    fun withAccount(email: String?): DriveUri = copy(account = email)

    companion object {
        const val SCHEME = "gdrive://"

        fun isDrive(url: String?): Boolean = url?.startsWith(SCHEME) == true

        fun parse(url: String?): DriveUri? {
            if (!isDrive(url)) return null
            val rest = url!!.removePrefix(SCHEME)
            val path = rest.substringBefore('?')
            val params = rest.substringAfter('?', "")
                .split('&')
                .filter { it.contains('=') }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
            val key = params["rk"]?.takeIf { it.isNotBlank() }
            val account = params["acct"]?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }?.takeIf { it.isNotBlank() }
            val parts = path.split('/')
            val target = when {
                parts.size == 2 && parts[0] == "file" -> DriveRef.File(parts[1], key)
                parts.size == 3 && parts[0] == "doc" -> DriveRef.Doc(DocType.ofPath(parts[1]) ?: return null, parts[2], key)
                else -> return null
            }
            if (target.id.isBlank()) return null
            return DriveUri(target, account)
        }
    }
}
