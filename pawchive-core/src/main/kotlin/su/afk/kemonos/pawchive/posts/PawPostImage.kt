package su.afk.kemonos.pawchive.posts

import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.pawchive.download.PawFileKind

/**
 * Путь первой картинки поста: обложка, если она картинка, иначе первое
 * вложение-картинка сверху списка. GIF считается картинкой. Видео, архивы
 * и прочее пропускаются.
 */
fun firstPostImagePath(post: PostDomain): String? {
    val cover = post.file
    if (cover != null && isDisplayImage(cover.name, cover.path)) return cover.path

    return post.attachments
        .firstOrNull { isDisplayImage(it.name, it.path) }
        ?.path
        ?.takeIf { it.isNotBlank() }
}

private fun isDisplayImage(name: String?, path: String): Boolean {
    if (path.isBlank() || path.endsWith(".bin", ignoreCase = true)) return false
    val kind = PawFileKind.classify(name, path)
    return kind == PawFileKind.IMAGE || kind == PawFileKind.GIF
}
