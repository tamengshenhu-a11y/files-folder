package su.afk.kemonos.pikpak.data.token

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import su.afk.kemonos.pikpak.data.PikPakClientConfig
import su.afk.kemonos.pikpak.data.api.PikPakAuthApi
import su.afk.kemonos.pikpak.data.dto.auth.CaptchaInitRequestDto
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Токен `x-captcha-token` для запросов к диску.
 *
 * Диск отвечает `captcha_invalid` на любой запрос без этого заголовка — токен
 * нужен не только входу по паролю, а вообще всем вызовам API.
 *
 * Токен выдаётся под конкретное действие вида `GET:/drive/v1/files`, поэтому
 * кэш ведётся по действию: токен от одной ручки на другой не подойдёт.
 */
@Singleton
internal class PikPakCaptchaProvider @Inject constructor(
    private val api: PikPakAuthApi,
    private val tokenStore: PikPakTokenStore,
    private val deviceId: PikPakDeviceId,
    private val captchaSign: PikPakCaptchaSign,
) {

    private data class Entry(val token: String, val expiresAtMs: Long)

    private val mutex = Mutex()
    private val cache = mutableMapOf<String, Entry>()

    /**
     * @param action `{METHOD}:{path}` вызываемой ручки диска.
     * @param force запросить новый токен, даже если прежний ещё не истёк.
     */
    suspend fun token(action: String, force: Boolean = false): String? = mutex.withLock {
        val now = System.currentTimeMillis()

        val known = cache[action]
        if (!force && known != null && now < known.expiresAtMs) return@withLock known.token

        val tokens = tokenStore.tokens() ?: return@withLock null

        val timestamp = now.toString()

        val meta = buildMap {
            put("captcha_sign", captchaSign.of(timestamp).orEmpty())
            put("client_version", PikPakClientConfig.CLIENT_VERSION)
            put("package_name", PikPakClientConfig.PACKAGE_NAME)
            put("timestamp", timestamp)
            put("user_id", tokens.userId)
        }

        val response = runCatching {
            api.captchaInit(
                authorization = "Bearer ${tokens.accessToken}",
                body = CaptchaInitRequestDto(
                    clientId = PikPakClientConfig.CLIENT_ID,
                    action = action,
                    deviceId = deviceId.value,
                    /** Прежний токен продлевается: так сервер не считает клиента новым. */
                    captchaToken = known?.token.orEmpty(),
                    meta = meta,
                    redirectUri = PikPakClientConfig.REDIRECT_URI,
                )
            )
        }.getOrNull() ?: return@withLock null

        val body = response.body()
        if (!response.isSuccessful) return@withLock null

        /** Непустой url = проверку нужно проходить руками в браузере. */
        if (!body?.url.isNullOrBlank()) return@withLock null

        val token = body?.captchaToken?.takeIf { it.isNotBlank() } ?: return@withLock null

        cache[action] = Entry(
            token = token,
            expiresAtMs = now +
                ((body.expiresIn ?: DEFAULT_TTL_SECONDS) * MILLIS_IN_SECOND) - SKEW_MS,
        )

        token
    }

    /** Сервер отверг токен действия: следующий запрос должен взять новый. */
    suspend fun invalidate(action: String) {
        mutex.withLock { cache.remove(action) }
    }

    private companion object {
        const val DEFAULT_TTL_SECONDS = 300L
        const val MILLIS_IN_SECOND = 1000L

        /** Запас, чтобы токен не протух прямо в полёте. */
        const val SKEW_MS = 30_000L
    }
}
