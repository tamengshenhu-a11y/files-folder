package su.afk.kemonos.pawchive.account

import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.preferences.GetRootUrlUseCase
import su.afk.kemonos.utils.DispatcherProvider
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Вход на Pawchive обычной формой.
 *
 * Куку `session` хранит общий слой авторизации, а сетевой перехватчик подставляет
 * её в запросы избранного. Разбор ответа вынесен в [interpretLoginResponse],
 * чтобы его можно было проверить без сети.
 */
@Singleton
class PawAuthDataSource @Inject constructor(
    private val getRootUrl: GetRootUrlUseCase,
    private val dispatchers: DispatcherProvider,
) {

    /** Редиректы не разворачиваем: вся нужная правда в первом ответе. */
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
        val request = Request.Builder()
            .url(getRootUrl(site) + LOGIN_PATH)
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
                interpretLoginResponse(
                    code = response.code,
                    location = response.header("Location"),
                    session = sessionFromSetCookie(response.headers.values("Set-Cookie")),
                )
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

    private companion object {
        const val REDIRECT_LOCATION = "/artists"
    }
}
