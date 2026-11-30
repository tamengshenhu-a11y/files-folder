package su.afk.kemonos.pikpak.data.token

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import su.afk.kemonos.pikpak.di.PikPakEncryptedPrefs
import su.afk.kemonos.pikpak.domain.model.PikPakAccount
import su.afk.kemonos.pikpak.domain.model.PikPakTokens
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Токены и профиль PikPak.
 *
 * Токены — секрет, поэтому лежат в зашифрованных prefs, как и сессии сайтов.
 * Наружу отдаётся только [account]: наблюдателям UI знать токены незачем.
 */
@Singleton
internal class PikPakTokenStore @Inject constructor(
    @param:PikPakEncryptedPrefs private val prefs: SharedPreferences,
) {

    private val _account = MutableStateFlow(readAccount())
    val account: StateFlow<PikPakAccount?> = _account.asStateFlow()

    /**
     * Чтение и запись идут и из воркера, и из UI. Синхронизация здесь, а не
     * на уровне вызывающих: иначе обновление токена и вход гонятся за одну запись.
     */
    private val lock = Any()

    fun tokens(): PikPakTokens? = synchronized(lock) { readTokens() }

    fun saveTokens(tokens: PikPakTokens) = synchronized(lock) {
        prefs.edit(commit = true) {
            putString(KEY_ACCESS_TOKEN, tokens.accessToken)
            putString(KEY_REFRESH_TOKEN, tokens.refreshToken)
            putString(KEY_USER_ID, tokens.userId)
            putLong(KEY_EXPIRES_AT, tokens.expiresAtMs)
        }
        _account.value = readAccount()
    }

    /**
     * Логин и пароль для автоматического повторного входа.
     *
     * Лежат рядом с токенами, в том же EncryptedSharedPreferences: refresh-токен
     * по сути даёт тот же доступ, так что отдельного уровня защиты для пароля
     * здесь взяться неоткуда. Хранение включается только при входе по паролю.
     */
    fun saveCredentials(username: String, password: String) = synchronized(lock) {
        prefs.edit(commit = true) {
            putString(KEY_USERNAME, username)
            putString(KEY_PASSWORD, password)
        }
    }

    fun credentials(): Pair<String, String>? = synchronized(lock) {
        val username = prefs.getString(KEY_USERNAME, null)?.takeIf { it.isNotBlank() }
        val password = prefs.getString(KEY_PASSWORD, null)?.takeIf { it.isNotBlank() }

        if (username == null || password == null) null else username to password
    }

    fun saveProfile(displayName: String?, email: String?) = synchronized(lock) {
        prefs.edit(commit = true) {
            putString(KEY_DISPLAY_NAME, displayName)
            putString(KEY_EMAIL, email)
        }
        _account.value = readAccount()
    }

    fun clear() = synchronized(lock) {
        prefs.edit(commit = true) { clear() }
        _account.value = null
    }

    private fun readTokens(): PikPakTokens? {
        val access = prefs.getString(KEY_ACCESS_TOKEN, null)
        val refresh = prefs.getString(KEY_REFRESH_TOKEN, null) ?: return null
        /**
         * Access-токена может не быть: вход по вставленному refresh-токену
         * сохраняет только его, первый же запрос обменяет на access.
         */
        return PikPakTokens(
            accessToken = access.orEmpty(),
            refreshToken = refresh,
            userId = prefs.getString(KEY_USER_ID, null).orEmpty(),
            expiresAtMs = prefs.getLong(KEY_EXPIRES_AT, 0L),
        )
    }

    private fun readAccount(): PikPakAccount? {
        prefs.getString(KEY_REFRESH_TOKEN, null) ?: return null
        return PikPakAccount(
            userId = prefs.getString(KEY_USER_ID, null).orEmpty(),
            displayName = prefs.getString(KEY_DISPLAY_NAME, null),
            email = prefs.getString(KEY_EMAIL, null),
        )
    }

    private companion object {
        const val KEY_ACCESS_TOKEN = "pikpak_access_token"
        const val KEY_REFRESH_TOKEN = "pikpak_refresh_token"
        const val KEY_USER_ID = "pikpak_user_id"
        const val KEY_EXPIRES_AT = "pikpak_expires_at"
        const val KEY_DISPLAY_NAME = "pikpak_display_name"
        const val KEY_EMAIL = "pikpak_email"
        const val KEY_USERNAME = "pikpak_username"
        const val KEY_PASSWORD = "pikpak_password"
    }
}
