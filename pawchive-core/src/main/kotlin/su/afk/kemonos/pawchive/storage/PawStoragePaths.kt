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

/**
 * Путь [file] относительно [base], если он лежит внутри; иначе null.
 * Сравнивается по канонической форме, так что «..» и ссылки не обманут.
 */
fun relativeUnder(base: java.io.File, file: java.io.File): String? {
    val root = runCatching { base.canonicalFile }.getOrNull() ?: return null
    val target = runCatching { file.canonicalFile }.getOrNull() ?: return null
    val prefix = root.path.trimEnd(java.io.File.separatorChar) + java.io.File.separator
    return if (target.path.startsWith(prefix)) target.path.removePrefix(prefix) else null
}

/**
 * Где окажется файл [downloaderPath] после переноса:
 * `<основа>/<папка>/<остальное>` → `<finalRootOf(папка)>/<остальное>`.
 *
 * Только строки, без диска: для списка, который обновляется каждую секунду.
 * null — файл лежит не под [bases] или путь не похож на загрузку.
 */
fun relocatedPath(downloaderPath: String, bases: List<String>, finalRootOf: (String) -> String): String? {
    val path = downloaderPath.replace('\\', '/')
    val relative = bases.firstNotNullOfOrNull { base ->
        val prefix = base.replace('\\', '/').trimEnd('/') + "/"
        path.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
    } ?: return null
    val rootName = relative.substringBefore('/').trim()
    if (rootName.isEmpty()) return null
    val rest = pathAboveDownloads(relative, rootName) ?: return null
    return finalRootOf(rootName).replace('\\', '/').trimEnd('/') + "/" + rest
}
