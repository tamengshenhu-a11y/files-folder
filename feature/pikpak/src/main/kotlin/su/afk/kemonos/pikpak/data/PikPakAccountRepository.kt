package su.afk.kemonos.pikpak.data

import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import su.afk.kemonos.pikpak.data.api.PikPakAuthApi
import su.afk.kemonos.pikpak.data.token.PasswordSignInResult
import su.afk.kemonos.pikpak.data.token.PikPakPasswordSignIn
import su.afk.kemonos.pikpak.data.token.PikPakTokenRefresher
import su.afk.kemonos.pikpak.data.token.PikPakTokenStore
import su.afk.kemonos.pikpak.domain.model.PikPakAccount
import su.afk.kemonos.pikpak.domain.model.PikPakTokens
import su.afk.kemonos.pikpak.domain.repository.IPikPakAccountRepository
import su.afk.kemonos.pikpak.domain.repository.PikPakSignInResult
import javax.inject.Inject
import javax.inject.Singleton
import su.afk.kemonos.utils.DispatcherProvider

@Singleton
internal class PikPakAccountRepository @Inject constructor(
    private val api: PikPakAuthApi,
    private val tokenStore: PikPakTokenStore,
    private val refresher: PikPakTokenRefresher,
    private val passwordSignIn: PikPakPasswordSignIn,
    private val dispatchers: DispatcherProvider,
) : IPikPakAccountRepository {

    override val account: StateFlow<PikPakAccount?> = tokenStore.account

    override suspend fun signInWithRefreshToken(
        refreshToken: String,
    ): PikPakSignInResult = withContext(dispatchers.io) {
        val token = refreshToken.trim()
        if (token.isEmpty()) return@withContext PikPakSignInResult.InvalidCredentials(null)

        /**
         * Кладём токен до обмена: [PikPakTokenRefresher] читает его из хранилища.
         * При неудаче запись снимаем, чтобы не остаться с заведомо мёртвой сессией.
         */
        tokenStore.saveTokens(
            PikPakTokens(
                accessToken = "",
                refreshToken = token,
                userId = "",
                expiresAtMs = 0L,
            )
        )

        try {
            val tokens = refresher.refresh(invalidAccessToken = null)
            loadProfile(tokens.accessToken)
            PikPakSignInResult.Success(account.value ?: PikPakAccount(tokens.userId, null, null))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            tokenStore.clear()
            PikPakSignInResult.InvalidCredentials(e.message)
        }
    }

    override suspend fun signInWithPassword(
        username: String,
        password: String,
    ): PikPakSignInResult = withContext(dispatchers.io) {
        when (val result = passwordSignIn.signIn(username, password)) {
            is PasswordSignInResult.Success -> {
                /**
                 * Сохраняем пару только после успешного входа: по ней
                 * [PikPakTokenRefresher] восстановит сессию, когда refresh-токен
                 * перестанет работать.
                 */
                tokenStore.saveCredentials(username, password)
                loadProfile(result.tokens.accessToken)

                PikPakSignInResult.Success(
                    account.value ?: PikPakAccount(result.tokens.userId, null, null)
                )
            }

            PasswordSignInResult.CaptchaRequired -> PikPakSignInResult.CaptchaRequired

            is PasswordSignInResult.Rejected ->
                PikPakSignInResult.InvalidCredentials(result.message)
        }
    }

    override suspend fun signOut() = withContext(dispatchers.io) {
        tokenStore.clear()
    }

    private suspend fun loadProfile(accessToken: String) {
        if (accessToken.isEmpty()) return

        runCatching { api.me("Bearer $accessToken") }
            .getOrNull()
            ?.body()
            ?.let { user -> tokenStore.saveProfile(displayName = user.name, email = user.email) }
    }

}
