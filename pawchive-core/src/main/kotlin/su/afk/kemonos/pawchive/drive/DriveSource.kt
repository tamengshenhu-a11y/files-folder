package su.afk.kemonos.pawchive.drive

import android.app.DownloadManager
import okhttp3.OkHttpClient
import su.afk.kemonos.download.api.IDownloadSourceResolver
import su.afk.kemonos.download.api.ResolvedSource
import su.afk.kemonos.download.api.SourceFailure
import su.afk.kemonos.utils.net.SourcePolitePolicy
import su.afk.kemonos.utils.net.SourceRequestPacer
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Клиенты Drive на весь процесс.
 *
 * Запросы к Google встают в ту же очередь, что и к источнику
 * ([SourceRequestPacer]): не чаще раза в 1,3 с — у Google в robots.txt
 * просьба о секунде. Подпись та же, что у загрузок.
 */
@Singleton
class DriveClients @Inject constructor() {
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val userAgent: String = SourcePolitePolicy.userAgent(SourcePolitePolicy.APP_VERSION, SourcePolitePolicy.CONTACT)

    val web: DriveWeb by lazy { DriveWeb(http, userAgent, pace = { SourceRequestPacer.awaitTurn() }) }
    val api: DriveApi by lazy { DriveApi(http, userAgent, pace = { SourceRequestPacer.awaitTurn() }) }
}

/**
 * Запрос за ссылкой `gdrive://…` — перед каждой попыткой передачи.
 *
 * Без учётной записи — публичный адрес скачивания (страница входа или
 * «лимит исчерпан» вместо файла отклоняются). С учётной записью — Drive API
 * со свежим токеном: токен живёт час, а загрузка большого архива и её
 * продолжение после обрыва — дольше.
 */
@Singleton
class DriveSourceResolver @Inject constructor(
    private val clients: DriveClients,
    private val tokens: Optional<DriveTokenSource>,
) : IDownloadSourceResolver {

    /** Последний выданный токен каждой учётной записи: его гасим после 401. */
    private val issued = ConcurrentHashMap<String, String>()

    override fun handles(url: String): Boolean = DriveUri.isDrive(url)

    override suspend fun resolve(url: String, retry: Boolean): ResolvedSource {
        val uri = DriveUri.parse(url) ?: return ResolvedSource.Refused(DownloadManager.ERROR_UNKNOWN)
        val account = uri.account
        if (account == null) {
            val address = when (val target = uri.target) {
                is DriveRef.File -> clients.web.downloadUrl(target)
                is DriveRef.Doc -> clients.web.exportUrl(target)
                else -> return ResolvedSource.Refused(DownloadManager.ERROR_UNKNOWN)
            }
            return ResolvedSource.Http(
                address,
                rejectHtml = true,
                signInHosts = setOf(DriveHosts.SIGN_IN_HOST),
                limitMarkers = LIMIT_MARKERS,
            )
        }
        val source = tokens.orElse(null) ?: return ResolvedSource.Refused(SourceFailure.ACCOUNT_UNAVAILABLE)
        if (retry) issued.remove(account)?.let { source.invalidate(it) }
        return when (val token = source.token(account)) {
            is DriveToken.Ready -> {
                issued[account] = token.value
                val address = when (val target = uri.target) {
                    is DriveRef.File -> clients.api.mediaUrl(target)
                    is DriveRef.Doc -> clients.api.exportUrl(target)
                    else -> return ResolvedSource.Refused(DownloadManager.ERROR_UNKNOWN)
                }
                /** Ошибки Drive API приходят кодом с JSON, а HTML здесь — это сам файл. */
                ResolvedSource.Http(address, headers = clients.api.headers(token.value, uri.target), rejectHtml = false)
            }
            DriveToken.NeedsConfirm -> ResolvedSource.Refused(SourceFailure.ACCOUNT_CONFIRM)
            DriveToken.NotOnDevice -> ResolvedSource.Refused(SourceFailure.ACCOUNT_UNAVAILABLE)
            is DriveToken.Unavailable -> ResolvedSource.Refused(SourceFailure.ACCOUNT_UNAVAILABLE)
        }
    }

    override fun webUrl(url: String): String? = DriveUri.parse(url)?.webUrl()

    private companion object {
        val LIMIT_MARKERS = listOf("quota exceeded", "too many users have viewed or downloaded")
    }
}
