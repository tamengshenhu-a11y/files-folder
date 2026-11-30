package su.afk.kemonos.pawchive.storage

/**
 * Куда переезжает файл из `Downloads/<корень>/...`.
 *
 * Корень на уровень выше Downloads: `/storage/emulated/0/<корень>/...`.
 * Если относительный путь не начинается с этого корня, переносить нечего.
 */
fun pathAboveDownloads(downloadsRelative: String, rootName: String): String? {
    val normalized = downloadsRelative.replace('\\', '/').trim('/')
    val prefix = rootName.trim('/').ifBlank { return null } + "/"
    if (!normalized.startsWith(prefix)) return null
    val rest = normalized.removePrefix(prefix)
    return rest.takeIf { it.isNotBlank() && !rest.split('/').any { part -> part == ".." || part.isBlank() } }
}
