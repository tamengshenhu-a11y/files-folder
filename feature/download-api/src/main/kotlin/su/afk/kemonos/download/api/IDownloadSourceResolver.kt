package su.afk.kemonos.download.api

/**
 * Ссылки, которые не являются адресом http(s), например `gdrive://file/<id>`:
 * какой запрос за ними стоит, решается только в начале передачи.
 *
 * Ссылка остаётся именем загрузки в списке и в отметке «уже скачано», а
 * запрос за ней может меняться: публичный адрес или Drive API со свежим
 * токеном выбранной учётной записи. Такие ссылки качает только загрузчик
 * самого приложения ([IDownloadUtil.enqueueQueueDownload]); системный их не умеет.
 *
 * Не привязан — каждая ссылка качается как есть, как раньше.
 */
interface IDownloadSourceResolver {

    /** Ссылка из тех, что разбирает этот резолвер. */
    fun handles(url: String): Boolean

    /**
     * Какой запрос сделать за [url] сейчас.
     *
     * @param retry прошлый ответ был 401: токен в нём истёк, нужен новый.
     */
    suspend fun resolve(url: String, retry: Boolean): ResolvedSource

    /** Адрес, который человек откроет в браузере, — для списка загрузок. */
    fun webUrl(url: String): String? = null
}

sealed interface ResolvedSource {

    /**
     * @param rejectHtml веб-страница вместо файла значит, что файла сейчас не
     * дают (страница входа, «лимит скачиваний исчерпан»): сохранять её под
     * именем файла нельзя.
     * @param signInHosts перенаправление, закончившееся на одном из этих
     * хостов, значит, что файл открывается только после входа ([SourceFailure.NEEDS_ACCOUNT]).
     */
    data class Http(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val rejectHtml: Boolean = true,
        val signInHosts: Set<String> = emptySet(),
        /** Слова страницы «лимит исчерпан» (в нижнем регистре): такая страница — [SourceFailure.LIMITED]. */
        val limitMarkers: List<String> = emptyList(),
    ) : ResolvedSource

    /** Сейчас не качается; [reason] станет причиной строки, как код сервера. */
    data class Refused(val reason: Int) : ResolvedSource
}

/**
 * Причины неудачных строк, которые не коды HTTP (100–599) и не ERROR_*
 * системного загрузчика (1000–1009).
 */
object SourceFailure {
    /** Сервер прислал веб-страницу вместо файла. */
    const val NOT_A_FILE = 1500

    /** Файл открывается только после входа в учётную запись. */
    const val NEEDS_ACCOUNT = 1501

    /** Выбранную учётную запись Google сначала нужно подтвердить в приложении. */
    const val ACCOUNT_CONFIRM = 1502

    /** Вход в Google в этой сборке или на этом устройстве недоступен. */
    const val ACCOUNT_UNAVAILABLE = 1503

    /** Лимит скачиваний файла у сервера исчерпан (Google Drive: до суток). Позже получится. */
    const val LIMITED = 1504
}

/** Что значит неудача для того, кто захочет файл ещё раз. */
enum class FailureKind {
    /** Файла у источника нет и не будет: повтор не поможет, дальше его пропускают. */
    GONE,

    /** Не вышло сейчас (лимит, перебой, сеть): позже получится. */
    LATER,

    /** Нужен человек: выбрать или подтвердить учётную запись. */
    NEEDS_YOU,
}

/**
 * Чем «не скачать» отличается от «не скачалось».
 *
 * Скачать нельзя только то, чего у источника нет: 404 и 410. Pawchive так
 * отвечает на файлы, удалённые со всех его серверов (n1–n4 проверены), Google
 * Drive — на удалённые. Всё остальное — 429, 5xx, обрывы, лимит Drive,
 * страница вместо файла — проходит само, и такие файлы пробуются снова.
 */
object DownloadFailures {
    val GONE_CODES: Set<Int> = setOf(404, 410)

    fun kindOf(reason: Int?): FailureKind = when (reason) {
        in GONE_CODES -> FailureKind.GONE
        SourceFailure.NEEDS_ACCOUNT,
        SourceFailure.ACCOUNT_CONFIRM,
        SourceFailure.ACCOUNT_UNAVAILABLE -> FailureKind.NEEDS_YOU
        else -> FailureKind.LATER
    }

    fun isGone(reason: Int?): Boolean = reason in GONE_CODES
}
