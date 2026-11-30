package su.afk.kemonos.pawchive.posts

/**
 * Сколько подождать после ответа, который просит не торопиться.
 *
 * 429 и 503 — сервер занят. Берём Retry-After, если он в секундах, иначе полминуты.
 * Остальные коды не задерживаем: это не просьба подождать.
 */
fun httpBackoffMs(code: Int, retryAfterHeader: String?): Long? {
    if (code != 429 && code != 503) return null
    val seconds = retryAfterHeader?.trim()?.toLongOrNull()?.coerceIn(1L, 120L) ?: 30L
    return seconds * 1_000L
}
