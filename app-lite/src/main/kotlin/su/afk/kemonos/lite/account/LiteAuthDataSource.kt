package su.afk.kemonos.lite.account

import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.preferences.GetRootUrlUseCase
import su.afk.kemonos.utils.DispatcherProvider
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Вход на сайт обычной формой.
 *
 * Сайт отвечает редиректом и кукой `session`; её и хранит слой авторизации, а
 * дальше её подставляет сетевой перехватчик. Отказ выглядит так же — редирект
 * с кукой, — но возвращает на ту же форму, по адресу это и видно.
 *
 * Своя, а не общая: разбор формы живёт внутри фичи профиля, вместе с её
 * экранами, а эта сборка берёт оттуда только избранное.
 */
@Singleton
class LiteAuthDataSource @Inject constructor(
    private val getRootUrl: GetRootUrlUseCase,
    private val dispatchers: DispatcherProvider,
) {

    /** Редиректы не разворачиваем: вся нужная нам правда в первом ответе. */
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun login(
        site: SelectedSite,
        username: String,
        password: String,
    ): LoginOutcome = withContext(dispatchers.io) {
        val url = getRootUrl(site) + LOGIN_PATH

        val request = Request.Builder()
            .url(url)
            .post(
                FormBody.Builder()
                    .add("username", username)
                    .add("password", password)
                    .add("location", REDIRECT_LOCATION)
                    .build()
            )
            .build()

        runCatching {
            client.newCall(request).execute().use { response ->
                val session = response.headers.sessionCookie()

                val backToForm = response.header("Location").orEmpty()
                    .substringBefore('?')
                    .trimEnd('/')
                    .endsWith(LOGIN_PATH)

                when {
                    response.isRedirect && !backToForm && !session.isNullOrBlank() ->
                        LoginOutcome.Success(session)

                    response.isRedirect -> LoginOutcome.Rejected
                    else -> LoginOutcome.Failed("HTTP ${response.code}")
                }
            }
        }.getOrElse { error -> LoginOutcome.Failed(error.message ?: "network error") }
    }

    suspend fun logout(site: SelectedSite, session: String): Boolean = withContext(dispatchers.io) {
        val request = Request.Builder()
            .url(getRootUrl(site) + LOGOUT_PATH)
            .header("Cookie", "session=$session")
            .get()
            .build()

        runCatching {
            client.newCall(request).execute().use { it.isSuccessful || it.isRedirect }
        }.getOrDefault(false)
    }

    private fun Headers.sessionCookie(): String? = values("Set-Cookie")
        .firstOrNull { it.startsWith("session=") }
        ?.substringAfter("session=")
        ?.substringBefore(';')
        ?.takeIf { it.isNotBlank() }

    private companion object {
        const val LOGIN_PATH = "/account/login"
        const val LOGOUT_PATH = "/account/logout"
        const val REDIRECT_LOCATION = "/artists"
    }
}

sealed interface LoginOutcome {
    data class Success(val session: String) : LoginOutcome

    /** Сайт вернул на форму: обычно неверная пара логин-пароль. */
    data object Rejected : LoginOutcome

    data class Failed(val message: String) : LoginOutcome
}
