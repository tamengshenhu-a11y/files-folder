package su.afk.kemonos.pikpak.data.token

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import su.afk.kemonos.pikpak.data.PikPakClientConfig
import su.afk.kemonos.pikpak.data.api.PikPakAuthApi
import su.afk.kemonos.pikpak.data.dto.auth.RefreshTokenRequestDto
import su.afk.kemonos.pikpak.domain.model.PikPakTokens
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Сессия PikPak протухла и восстановить её автоматически нельзя. */
internal class PikPakAuthExpiredException(message: String) : IllegalStateException(message)

/**
 * Обмен refresh-токена на access, с повторным входом как запасным путём.
 *
 * Обновление сделано single-flight: параллельные загрузки упираются в 401
 * одновременно, и без общего мьютекса каждая сожгла бы свой refresh-токен.
 */
@Singleton
internal class PikPakTokenRefresher @Inject constructor(
    private val api: Provider<PikPakAuthApi>,
    private val tokenStore: PikPakTokenStore,
    private val signIn: Provider<PikPakPasswordSignIn>,
) {

    private val mutex = Mutex()

    /** Когда сервер в последний раз отказал и войти заново тоже не вышло. */
    @Volatile
    private var rejectedAtMs = 0L

    /**
     * @param invalidAccessToken токен, который вызывающий уже признал негодным.
     *        Если в хранилище лежит другой — значит, обновление уже прошло в
     *        соседней корутине, и повторно жечь refresh не нужно.
     */
    suspend fun refresh(invalidAccessToken: String?): PikPakTokens =
        mutex.withLock { refreshLocked(invalidAccessToken) }

    private suspend fun refreshLocked(invalidAccessToken: String?): PikPakTokens {
        val current = tokenStore.tokens()
            ?: throw PikPakAuthExpiredException("PikPak account is not connected")

        /**
         * Сессию только что не удалось восстановить — повторять бессмысленно.
         *
         * Без этого каждый из сотен файлов в очереди бьёт в ручку токена
         * отдельным запросом.
         */
        if (System.currentTimeMillis() - rejectedAtMs < REJECTION_COOLDOWN_MS) {
            throw PikPakAuthExpiredException("PikPak session is not valid, reconnect the account")
        }

        if (invalidAccessToken != null &&
            current.accessToken.isNotEmpty() &&
            current.accessToken != invalidAccessToken
        ) {
            return current
        }

        return exchangeRefreshToken(current) ?: signInAgain()
    }

    /** @return null, если сервер отверг refresh-токен. */
    private suspend fun exchangeRefreshToken(current: PikPakTokens): PikPakTokens? {
        val response = runCatching {
            api.get().refreshToken(
                RefreshTokenRequestDto(
                    clientId = PikPakClientConfig.CLIENT_ID,
                    clientSecret = PikPakClientConfig.CLIENT_SECRET.takeIf { it.isNotEmpty() },
                    refreshToken = current.refreshToken,
                )
            )
        }.getOrNull() ?: return null

        if (!response.isSuccessful) return null

        val body = response.body() ?: return null
        val accessToken = body.accessToken?.takeIf { it.isNotBlank() } ?: return null

        val updated = PikPakTokens(
            accessToken = accessToken,
            /** Сервер не всегда ротирует refresh — тогда оставляем прежний. */
            refreshToken = body.refreshToken?.takeIf { it.isNotBlank() } ?: current.refreshToken,
            userId = body.sub?.takeIf { it.isNotBlank() } ?: current.userId,
            expiresAtMs = body.expiresIn
                ?.takeIf { it > 0 }
                ?.let { System.currentTimeMillis() + it * MILLIS_IN_SECOND }
                ?: 0L,
        )

        tokenStore.saveTokens(updated)
        rejectedAtMs = 0L
        return updated
    }

    /**
     * Полный вход по сохранённым логину и паролю.
     *
     * Refresh-токен перестаёт работать не только от истечения: сброс сессии на
     * стороне сервиса или смена версии клиента дают тот же отказ. Без этого
     * шага очередь из сотен файлов вставала бы до ручного переподключения.
     */
    private suspend fun signInAgain(): PikPakTokens {
        val credentials = tokenStore.credentials() ?: reject()

        val result = runCatching { signIn.get().signIn(credentials.first, credentials.second) }
            .getOrNull()

        if (result is PasswordSignInResult.Success) {
            rejectedAtMs = 0L
            return result.tokens
        }

        reject()
    }

    private fun reject(): Nothing {
        rejectedAtMs = System.currentTimeMillis()
        throw PikPakAuthExpiredException("PikPak session expired, reconnect the account")
    }

    /** Действующий access-токен: обновляет его, если срок уже вышел. */
    suspend fun validAccessToken(): String {
        val current = tokenStore.tokens()
            ?: throw PikPakAuthExpiredException("PikPak account is not connected")

        if (current.accessToken.isNotEmpty() && !current.isExpired()) return current.accessToken

        return refresh(invalidAccessToken = current.accessToken.takeIf { it.isNotEmpty() })
            .accessToken
    }

    private companion object {
        const val REJECTION_COOLDOWN_MS = 60_000L
        const val MILLIS_IN_SECOND = 1000L
    }
}
