package su.afk.kemonos.utils.download

/**
 * Имя файла загрузки: `{номер поста}_{ГГГГММДД}_{заголовок}_{номер файла}.{ext}`.
 *
 * Порядковые номера нужны, чтобы папка автора читалась в порядке публикации:
 * дата в имени этого не даёт — у постов одного дня она совпадает, а сортировка
 * по имени всё равно идёт посимвольно.
 *
 * Номер поста считается от старого к новому. Обратный порядок пришлось бы
 * пересчитывать при каждом новом посте, то есть переименовывать всё уже
 * скачанное.
 */
object DownloadFileName {

    private const val MAX_TITLE_LEN = 60

    private val FORBIDDEN = Regex("""[\\/:*?"<>|]""")
    private val DATE = Regex("""^(\d{4})-(\d{2})-(\d{2})""")

    /** Дата неизвестна: место в имени занимаем, чтобы столбцы не разъезжались. */
    private const val UNKNOWN_DATE = "00000000"

    /**
     * @param postIndex порядковый номер поста, начиная с 1; null — пост скачивают
     *                  поштучно и его место в ленте неизвестно.
     * @param published дата публикации в виде ISO-строки источника.
     * @param fileIndex порядковый номер файла внутри поста, начиная с 1.
     * @param originalName имя файла у источника: из него берётся расширение.
     */
    /**
     * Начало имён всех файлов поста: `{номер поста}_{ГГГГММДД}_{заголовок}_`.
     *
     * Номер файла и расширение зависят от того, что окажется внутри архивов,
     * поэтому целиком имя известно только после скачивания. Начало же известно
     * сразу — по нему видно, лежит ли пост в облаке, ещё до первого байта.
     */
    fun prefix(postIndex: Int?, published: String?, title: String?): String = buildString {
        append("%04d".format(postIndex ?: 0))
        append('_')
        append(dateOf(published))
        append('_')
        append(sanitizedTitle(title))
        append('_')
    }

    fun build(
        postIndex: Int?,
        published: String?,
        title: String?,
        fileIndex: Int,
        originalName: String?,
        url: String,
    ): String {
        val extension = extensionOf(originalName) ?: extensionOf(urlFileName(url))

        val name = buildString {
            append("%04d".format(postIndex ?: 0))
            append('_')
            append(dateOf(published))
            append('_')
            append(sanitizedTitle(title))
            append('_')
            append("%02d".format(fileIndex))
        }

        return if (extension.isNullOrBlank()) name else "$name.$extension"
    }

    /**
     * Имя файла, извлечённого из архива, который уже лежит в облаке:
     * `{номер поста}_{ГГГГММДД}_{заголовок}_{номер архива}({номер внутри}).{ext}`.
     *
     * Номер архива сохраняется, а внутренний идёт в скобках — так содержимое
     * встаёт ровно туда, где был архив: `_02(001)` сортируется между `_02` и
     * `_03`. Перенумеровывать соседей не требуется, а это важно: файлы,
     * лежащие в облаке, у источника уже не существуют, и тронуть их — значит
     * рискнуть тем, чего не восстановить.
     *
     * Внутренний номер трёхзначный: в архиве бывают сотни файлов, а при
     * коротком номере `(10)` встало бы между `(1)` и `(2)`.
     */
    fun archiveEntry(
        postIndex: Int?,
        published: String?,
        title: String?,
        archiveIndex: Int,
        entryIndex: Int,
        originalName: String?,
    ): String {
        val extension = extensionOf(originalName)

        val name = buildString {
            append("%04d".format(postIndex ?: 0))
            append('_')
            append(dateOf(published))
            append('_')
            append(sanitizedTitle(title))
            append('_')
            append("%02d".format(archiveIndex))
            append('(')
            append("%03d".format(entryIndex))
            append(')')
        }

        return if (extension.isNullOrBlank()) name else "$name.$extension"
    }

    /**
     * Начало имён всех файлов, вышедших из одного архива: `..._02(`.
     *
     * По нему в облачной папке считают, сколько его содержимого уже доехало:
     * пока доехало не всё, сам архив оттуда убирать нельзя.
     */
    fun archiveEntryPrefix(
        postIndex: Int?,
        published: String?,
        title: String?,
        archiveIndex: Int,
    ): String = prefix(postIndex, published, title) + "%02d".format(archiveIndex) + "("

    /** Номер архива среди вложений поста, из его же имени: `..._02.zip`. */
    fun archiveIndexOf(fileName: String): Int? =
        ARCHIVE_INDEX.find(fileName)?.groupValues?.get(1)?.toIntOrNull()

    private val ARCHIVE_INDEX = Regex("""_(\d+)\.zip$""", RegexOption.IGNORE_CASE)

    /**
     * Имя папки распакованного архива:
     * `{номер поста}_{ГГГГММДД}_{заголовок}_{имя архива}_{номер архива}`.
     *
     * Расширения нет: это папка, а не файл. Разделители те же, что у файлов,
     * иначе папки и файлы в одном списке сортировались бы по-разному.
     *
     * @param zipIndex номер самого архива среди вложений поста, начиная с 1.
     */
    fun folder(
        postIndex: Int?,
        published: String?,
        title: String?,
        zipName: String?,
        zipIndex: Int,
    ): String = buildString {
        append("%04d".format(postIndex ?: 0))
        append('_')
        append(dateOf(published))
        append('_')
        append(sanitizedTitle(title))
        append('_')
        append(sanitizedTitle(zipName?.substringBeforeLast('.')))
        append('_')
        append("%02d".format(zipIndex))
    }

    /** "2026-08-24T10:29:21.002616" -> "20260824" */
    private fun dateOf(published: String?): String {
        val match = DATE.find(published.orEmpty().trim()) ?: return UNKNOWN_DATE
        val (year, month, day) = match.destructured
        return "$year$month$day"
    }

    private fun sanitizedTitle(title: String?): String =
        title.orEmpty()
            .replace(FORBIDDEN, "_")
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trim('.')
            .take(MAX_TITLE_LEN)
            .trim()
            .ifBlank { "untitled" }

    private fun extensionOf(fileName: String?): String? {
        val name = fileName?.trim().orEmpty()
        if (!name.contains('.')) return null

        return name.substringAfterLast('.')
            .takeIf { it.isNotBlank() && it.length <= MAX_EXTENSION_LEN && it.all(Char::isLetterOrDigit) }
    }

    /** Имя из ссылки: сначала `?f=`, затем последний сегмент пути. */
    private fun urlFileName(url: String): String {
        val withoutFragment = url.substringBefore('#')

        val fromQuery = withoutFragment.substringAfter("?f=", missingDelimiterValue = "")
            .substringBefore('&')
        if (fromQuery.isNotBlank()) return fromQuery

        return withoutFragment.substringBefore('?').substringAfterLast('/')
    }

    private const val MAX_EXTENSION_LEN = 5
}
