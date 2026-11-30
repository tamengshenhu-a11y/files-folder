package su.afk.kemonos.pikpak.domain.repository

import kotlinx.coroutines.flow.StateFlow
import su.afk.kemonos.pikpak.domain.model.PikPakAccount

/** Результат попытки подключить аккаунт. */
sealed interface PikPakSignInResult {
    data class Success(val account: PikPakAccount) : PikPakSignInResult

    /** Логин/пароль или токен отвергнуты сервером. */
    data class InvalidCredentials(val message: String?) : PikPakSignInResult

    /**
     * Сервер потребовал интерактивную проверку.
     *
     * Автоматически её не пройти, поэтому пользователю предлагается вход
     * по refresh-токену.
     */
    data object CaptchaRequired : PikPakSignInResult

    data class Failure(val message: String?) : PikPakSignInResult
}

interface IPikPakAccountRepository {

    val account: StateFlow<PikPakAccount?>

    /**
     * Вход по refresh-токену — основной путь: не требует ни пароля,
     * ни прохождения captcha.
     */
    suspend fun signInWithRefreshToken(refreshToken: String): PikPakSignInResult

    /** Вход по паролю. Зависит от актуальности captcha-подписи клиента. */
    suspend fun signInWithPassword(username: String, password: String): PikPakSignInResult

    suspend fun signOut()
}
