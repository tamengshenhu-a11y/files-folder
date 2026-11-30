package su.afk.kemonos.pikpak.data.token

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import su.afk.kemonos.pikpak.data.PikPakClientConfig
import javax.inject.Inject

/**
 * Общие заголовки клиента PikPak + прозрачное обновление access-токена и
 * captcha-токена.
 *
 * Один повтор на каждую причину и только он: если и обновлённые токены
 * отклонены, значит дело не в их свежести, а цикл повторов лишь заспамит
 * сервер.
 */
internal class PikPakAuthInterceptor @Inject constructor(
    private val refresher: PikPakTokenRefresher,
    private val deviceId: PikPakDeviceId,
    private val captcha: PikPakCaptchaProvider,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()

        /** Токен выдаётся под конкретную ручку, поэтому действие берётся из запроса. */
        val action = "${request.method}:${request.url.encodedPath}"

        val accessToken = runBlocking {
            runCatching { refresher.validAccessToken() }.getOrNull()
        }
        val captchaToken = runBlocking { captcha.token(action) }

        val response = chain.proceed(request.withPikPakHeaders(accessToken, captchaToken))

        return when {
            response.code == HTTP_UNAUTHORIZED ->
                retryWithFreshToken(chain, response, action, accessToken)

            /**
             * Диск отвечает 400, а не 401: причина видна только в теле, поэтому
             * заглядываем в него, не расходуя тело для вызывающего.
             */
            response.isCaptchaRejected() ->
                retryWithFreshCaptcha(chain, response, action, accessToken)

            else -> response
        }
    }

    private fun retryWithFreshToken(
        chain: Interceptor.Chain,
        response: Response,
        action: String,
        accessToken: String?,
    ): Response {
        /**
         * Токен передаётся именно тот, который отклонили: если в хранилище уже
         * другой, обновление прошло в соседней корутине. Без этого сотни
         * параллельных запросов устраивают шторм обновлений.
         */
        val refreshed = runBlocking {
            runCatching { refresher.refresh(invalidAccessToken = accessToken) }.getOrNull()
        } ?: return response

        /** Тело первого ответа больше не нужно, но соединение обязано быть закрыто. */
        response.close()

        /** Токен аккаунта сменился — captcha, выданная под прежний, тоже недействительна. */
        val captchaToken = runBlocking {
            captcha.invalidate(action)
            captcha.token(action, force = true)
        }

        return chain.proceed(
            chain.request().withPikPakHeaders(refreshed.accessToken, captchaToken)
        )
    }

    private fun retryWithFreshCaptcha(
        chain: Interceptor.Chain,
        response: Response,
        action: String,
        accessToken: String?,
    ): Response {
        val fresh = runBlocking {
            captcha.invalidate(action)
            captcha.token(action, force = true)
        } ?: return response

        response.close()

        return chain.proceed(chain.request().withPikPakHeaders(accessToken, fresh))
    }

    /** Тело читается через peek: обычный `string()` сделал бы ответ пустым. */
    private fun Response.isCaptchaRejected(): Boolean {
        if (code != HTTP_BAD_REQUEST) return false

        val body = runCatching { peekBody(ERROR_PEEK_BYTES).string() }.getOrNull() ?: return false
        return body.contains(CAPTCHA_ERROR)
    }

    private fun Request.withPikPakHeaders(
        accessToken: String?,
        captchaToken: String?,
    ): Request =
        newBuilder()
            .header("User-Agent", PikPakClientConfig.USER_AGENT)
            .header("Referer", PikPakClientConfig.REFERER)
            .header("x-client-id", PikPakClientConfig.CLIENT_ID)
            .header("x-client-version", PikPakClientConfig.CLIENT_VERSION)
            .header("x-device-id", deviceId.value)
            .header("country", "US")
            .apply {
                if (!accessToken.isNullOrEmpty()) {
                    header("Authorization", "Bearer $accessToken")
                }
                if (!captchaToken.isNullOrEmpty()) {
                    header("x-captcha-token", captchaToken)
                }
            }
            .build()

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_BAD_REQUEST = 400

        const val CAPTCHA_ERROR = "captcha_invalid"
        const val ERROR_PEEK_BYTES = 2048L
    }
}
