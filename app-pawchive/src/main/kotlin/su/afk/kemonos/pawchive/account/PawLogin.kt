package su.afk.kemonos.pawchive.account

internal const val LOGIN_PATH = "/account/login"
internal const val LOGOUT_PATH = "/account/logout"

sealed interface LoginOutcome {
    data class Success(val session: String) : LoginOutcome

    /** Сайт вернул на форму: обычно неверная пара логин-пароль. */
    data object Rejected : LoginOutcome

    data class Failed(val message: String) : LoginOutcome
}

/**
 * Разбор ответа формы входа.
 *
 * У Pawchive нет REST-входа: `/account/login` отвечает редиректом. Успех — уход
 * с формы и кука `session`. Отказ выглядит так же, но возвращает на ту же форму.
 */
internal fun interpretLoginResponse(
    code: Int,
    location: String?,
    session: String?,
): LoginOutcome {
    val backToForm = location.orEmpty()
        .substringBefore('?')
        .trimEnd('/')
        .endsWith(LOGIN_PATH)

    return when {
        code.isHttpRedirect && !backToForm && !session.isNullOrBlank() ->
            LoginOutcome.Success(session)

        code.isHttpRedirect -> LoginOutcome.Rejected
        else -> LoginOutcome.Failed("HTTP $code")
    }
}

internal fun sessionFromSetCookie(headers: List<String>): String? = headers
    .firstOrNull { it.startsWith("session=") }
    ?.substringAfter("session=")
    ?.substringBefore(';')
    ?.takeIf { it.isNotBlank() }

private val Int.isHttpRedirect: Boolean
    get() = this == 301 || this == 302 || this == 303 || this == 307 || this == 308
