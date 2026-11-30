package su.afk.kemonos.pawchive.download

import su.afk.kemonos.domain.MediaUrlScheme
import su.afk.kemonos.domain.models.AttachmentDomain
import su.afk.kemonos.domain.models.PostDomain
import su.afk.kemonos.utils.url.buildContentUrl

/**
 * Один файл, который прошёл отбор по типу.
 *
 * [postIndex] считается от старого поста к новому и совпадает с нумерацией
 * основной сборки. null — пост качают отдельно, его места в ленте не знаем.
 */
data class PlannedDownload(
    val url: String,
    val sourceName: String?,
    val kind: PawFileKind,
    val postId: String,
    val postTitle: String?,
    val postPublished: String?,
    val postIndex: Int?,
    val fileIndex: Int,
    /** Готовое имя (путь внутри папки поста) вместо сборки по схеме: так ложатся файлы Google Drive. */
    val overrideName: String? = null,
)

/**
 * Оставляет из ленты только файлы выбранных типов.
 *
 * Лента приходит от нового к старому. Для загрузки всего автора порядок
 * переворачивается, чтобы номер в имени файла не менялся от того, какой
 * сборкой пост забрали. Обложка, если она не продублирована во вложениях,
 * идёт первым файлом поста.
 */
fun planDownloads(
    postsNewestFirst: List<PostDomain>,
    selected: Set<PawFileKind>,
    urlOf: (AttachmentDomain) -> String,
    numberFromOldest: Boolean,
): List<PlannedDownload> {
    if (selected.isEmpty()) return emptyList()

    val ordered = if (numberFromOldest) postsNewestFirst.asReversed() else postsNewestFirst

    return ordered.flatMapIndexed { index, post ->
        val postIndex = if (numberFromOldest) index + 1 else null
        resolve(post, urlOf)
            .filter { it.kind in selected }
            .mapIndexed { fileIndex, file ->
                PlannedDownload(
                    url = file.url,
                    sourceName = file.name,
                    kind = file.kind,
                    postId = post.id,
                    postTitle = post.title,
                    postPublished = post.published ?: post.added,
                    postIndex = postIndex,
                    fileIndex = fileIndex + 1,
                )
            }
    }
}

/** Сколько файлов каждого вида лежит на посте. Для подписи в списке, без сети. */
fun PostDomain.fileKindCounts(): Map<PawFileKind, Int> {
    val sources = buildList {
        file?.let { add(it.name to it.path) }
        attachments.forEach { add(it.name to it.path) }
    }
    return sources
        .distinctBy { (_, path) -> path.substringBefore('?') }
        .mapNotNull { (name, path) -> PawFileKind.classify(name, path) }
        .groupingBy { it }
        .eachCount()
}

/**
 * Ключи ([FileIdentity]) файлов поста выбранных видов — для отметки «уже скачано».
 * Те же файлы, что взял бы [planDownloads], только без сборки ссылок.
 */
fun PostDomain.fileKeys(kinds: Set<PawFileKind>): Set<String> {
    val sources = buildList {
        file?.let { add(it.name to it.path) }
        attachments.forEach { add(it.name to it.path) }
    }
    return sources
        .filter { (name, path) -> PawFileKind.classify(name, path)?.let { it in kinds } == true }
        .mapNotNull { (_, path) -> FileIdentity.keyOf(path) }
        .toSet()
}

/**
 * Pawchive отдаёт в ленте старые адреса вида n1/n3, и те отвечают 404.
 *
 * Рабочий файл лежит на текущем файловом хосте, как на экране поста.
 * Пустой хост не подменяем: иначе сотрём единственный адрес, который есть.
 */
fun AttachmentDomain.pawchiveFileUrl(fileHost: String, scheme: MediaUrlScheme): String {
    val source = fileHost.takeIf { it.isNotBlank() }?.let { copy(server = it) } ?: this
    return source.buildContentUrl(scheme = scheme, fallbackBaseUrl = fileHost)
}

private data class ResolvedFile(
    val name: String?,
    val url: String,
    val kind: PawFileKind,
)

private fun resolve(
    post: PostDomain,
    urlOf: (AttachmentDomain) -> String,
): List<ResolvedFile> {
    val sources = buildList {
        post.file?.let { add(AttachmentDomain(server = null, path = it.path, name = it.name)) }
        addAll(post.attachments)
    }

    return sources
        .asSequence()
        .filter { it.path.isNotBlank() }
        .map { it to urlOf(it) }
        .filter { (_, url) -> url.isNotBlank() }
        .distinctBy { (_, url) -> url.substringBefore('?') }
        .mapNotNull { (attachment, url) ->
            val kind = PawFileKind.classify(attachment.name, url) ?: return@mapNotNull null
            ResolvedFile(name = attachment.name, url = url, kind = kind)
        }
        .toList()
}
