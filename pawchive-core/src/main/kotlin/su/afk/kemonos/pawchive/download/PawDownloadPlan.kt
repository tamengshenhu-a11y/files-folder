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
 * сборкой пост забрали.
 *
 * A file's number is its place among the post's attachments, as the post
 * lists them: the kinds left out and files of no known kind keep their
 * places, so the numbers have gaps rather than shift with the selection.
 * The cover counts at its place among the attachments when it is one of
 * them; a cover that is not comes first, as the post shows it.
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
            .map { file ->
                PlannedDownload(
                    url = file.url,
                    sourceName = file.name,
                    kind = file.kind,
                    postId = post.id,
                    postTitle = post.title,
                    postPublished = post.published ?: post.added,
                    postIndex = postIndex,
                    fileIndex = file.position,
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
    /** Place among the post's attachments, from 1 ([planDownloads]). */
    val position: Int,
)

private fun resolve(
    post: PostDomain,
    urlOf: (AttachmentDomain) -> String,
): List<ResolvedFile> {
    val attachments = post.attachments.filter { it.path.isNotBlank() }
    /** The cover is usually one of the attachments too: then it counts at that place. */
    val cover = post.file
        ?.takeIf { it.path.isNotBlank() }
        ?.takeIf { file -> attachments.none { it.path.substringBefore('?') == file.path.substringBefore('?') } }
        ?.let { AttachmentDomain(server = null, path = it.path, name = it.name) }
    val sources = listOfNotNull(cover) + attachments

    return sources
        .asSequence()
        .mapIndexed { index, attachment -> Triple(attachment, urlOf(attachment), index + 1) }
        .filter { (_, url) -> url.isNotBlank() }
        .distinctBy { (_, url) -> url.substringBefore('?') }
        .mapNotNull { (attachment, url, position) ->
            val kind = PawFileKind.classify(attachment.name, url) ?: return@mapNotNull null
            ResolvedFile(name = attachment.name, url = url, kind = kind, position = position)
        }
        .toList()
}
