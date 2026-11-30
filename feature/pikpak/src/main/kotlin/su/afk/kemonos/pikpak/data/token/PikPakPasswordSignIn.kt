package su.afk.kemonos.pikpak.data.token

import su.afk.kemonos.pikpak.data.PikPakClientConfig
import su.afk.kemonos.pikpak.data.api.PikPakAuthApi
import su.afk.kemonos.pikpak.data.dto.auth.CaptchaInitRequestDto
import su.afk.kemonos.pikpak.data.dto.auth.SignInRequestDto
import su.afk.kemonos.pikpak.domain.model.PikPakTokens
import javax.inject.Inject
import javax.inject.Singleton

/** Почему вход по паролю не удался. */
internal sealed interface PasswordSignInResult {

    data class Success(val tokens: PikPakTokens) : PasswordSignInResult

    /** Сервер требует пройти проверку вручную в браузере. */
    data object CaptchaRequired : PasswordSignInResult

    data class Rejected(val message: String?) : PasswordSignInResult
}

/**
 * Вход по логину и паролю.
 *
 * Вынесен из репозитория аккаунта, потому что нужен ещё и обновлению токена:
 * репозиторий сам зависит от [PikPakTokenRefresher], и вызов в обратную
 * сторону замкнул бы граф зависимостей.
 */
@Singleton
internal class PikPakPasswordSignIn @Inject constructor(
    private val api: PikPakAuthApi,
    private val tokenStore: PikPakTokenStore,
    private val deviceId: PikPakDeviceId,
    private val captchaSign: PikPakCaptchaSign,
) {

    suspend fun signIn(username: String, password: String): PasswordSignInResult {
        val captcha = requestCaptchaToken(username) ?: return PasswordSignInResult.CaptchaRequired

        val response = api.signIn(
            captchaToken = captcha,
            body = SignInRequestDto(
                clientId = PikPakClientConfig.CLIENT_ID,
                clientSecret = PikPakClientConfig.CLIENT_SECRET.takeIf { it.isNotEmpty() },
                username = username,
                password = password,
            ),
        )

        if (!response.isSuccessful) {
            return PasswordSignInResult.Rejected("HTTP ${response.code()}")
        }

        val body = response.body() ?: return PasswordSignInResult.Rejected("empty body")
        val refreshToken = body.refreshToken?.takeIf { it.isNotBlank() }
            ?: return PasswordSignInResult.Rejected("no refresh token")

        val tokens = PikPakTokens(
            accessToken = body.accessToken.orEmpty(),
            refreshToken = refreshToken,
            userId = body.sub.orEmpty(),
            expiresAtMs = body.expiresIn
                ?.takeIf { it > 0 }
                ?.let { System.currentTimeMillis() + it * MILLIS_IN_SECOND }
                ?: 0L,
        )

        tokenStore.saveTokens(tokens)
        return PasswordSignInResult.Success(tokens)
    }

    /**
     * @return null, если сервер требует интерактивную проверку либо подпись
     *         посчитать нечем (см. [PikPakClientConfig.captchaSalts]).
     */
    private suspend fun requestCaptchaToken(username: String): String? {
        val timestamp = System.currentTimeMillis().toString()

        val meta = buildMap {
            put("username", username)
            put("phone_number", "")
            put("email", "")
            put("package_name", PikPakClientConfig.PACKAGE_NAME)
            put("client_version", PikPakClientConfig.CLIENT_VERSION)
            put("timestamp", timestamp)
            put("user_id", "")
            captchaSign.of(timestamp)?.let { put("captcha_sign", it) }
        }

        val response = api.captchaInit(
            authorization = null,
            body = CaptchaInitRequestDto(
                clientId = PikPakClientConfig.CLIENT_ID,
                action = PikPakClientConfig.CAPTCHA_ACTION_SIGN_IN,
                deviceId = deviceId.value,
                captchaToken = "",
                meta = meta,
                redirectUri = PikPakClientConfig.REDIRECT_URI,
            )
        )

        val body = response.body()
        if (!response.isSuccessful) return null

        /** Непустой url = проверку нужно проходить руками в браузере. */
        if (!body?.url.isNullOrBlank()) return null

        return body?.captchaToken?.takeIf { it.isNotBlank() }
    }

    private companion object {
        const val MILLIS_IN_SECOND = 1000L
    }
}
