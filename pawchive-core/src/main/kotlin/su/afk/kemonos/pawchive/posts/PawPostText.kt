package su.afk.kemonos.pawchive.posts

import su.afk.kemonos.domain.models.PostDomain

/**
 * Короткая подпись поста в списке.
 *
 * В ленте обычно приходит [PostDomain.substring], полный текст — только у
 * открытого поста. Теги вычищаются, чтобы в строке не торчала разметка.
 */
fun postPreviewText(post: PostDomain): String {
    val raw = post.substring?.takeIf { it.isNotBlank() } ?: post.content.orEmpty()
    return raw
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace(Regex("\\s+"), " ")
        .trim()
}
