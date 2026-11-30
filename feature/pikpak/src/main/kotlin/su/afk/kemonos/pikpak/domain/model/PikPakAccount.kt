package su.afk.kemonos.pikpak.domain.model

/** Сохранённая сессия PikPak. Отсутствие записи = пользователь не вошёл. */
data class PikPakAccount(
    val userId: String,
    val displayName: String?,
    val email: String?,
)

internal data class PikPakTokens(
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    /** Момент истечения access-токена, ms. 0 = неизвестно, обновляем по 401. */
    val expiresAtMs: Long,
) {
    /**
     * Обновляем заранее: запрос, стартовавший на границе срока, иначе успевает
     * получить 401 уже после проверки.
     */
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        expiresAtMs > 0L && nowMs >= expiresAtMs - EXPIRY_SKEW_MS

    private companion object {
        const val EXPIRY_SKEW_MS = 60_000L
    }
}
