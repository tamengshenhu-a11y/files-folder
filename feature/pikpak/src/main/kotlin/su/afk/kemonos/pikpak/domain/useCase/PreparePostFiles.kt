package su.afk.kemonos.pikpak.domain.useCase

import su.afk.kemonos.pikpak.data.local.ExtractedFile
import su.afk.kemonos.pikpak.data.local.ZipExtractResult
import su.afk.kemonos.pikpak.data.local.ZipExtractor
import su.afk.kemonos.utils.download.DownloadFileName
import su.afk.kemonos.utils.download.PostFileEntry
import su.afk.kemonos.utils.download.PostFileOrder
import su.afk.kemonos.utils.download.TextFiles
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Файл поста, уже лежащий на устройстве и готовый к переносу. */
internal data class PreparedFile(
    val source: File,

    /** Итоговое имя по схеме «номер поста / дата / заголовок / номер файла». */
    val fileName: String,

    /**
     * Подпапка внутри папки автора: имя распакованного архива.
     * Пустая строка — файл лежит рядом с остальными (режим flat).
     */
    val subDir: String,

    /** Файл извлечён из архива и удаляется вместе с временной папкой. */
    val fromArchive: Boolean,
)

/**
 * Чем кончился один архив поста.
 *
 * @param candidates сколько паролей перебрали. Ноль — пароль взять было неоткуда.
 */
internal data class ArchiveOutcome(
    val fileName: String,
    val unpacked: Boolean,
    val candidates: Int,
)

internal data class PreparedPost(
    val files: List<PreparedFile>,

    /** Архивы, пароль к которым подобрать не удалось: переносим как есть. */
    val lockedArchives: List<File>,

    /** Исход по каждому архиву — и по удавшимся тоже: это история, а не список бед. */
    val archives: List<ArchiveOutcome>,
)

/**
 * Готовит файлы одного поста к переносу: распаковывает архивы, раскладывает
 * всё в общий порядок и присваивает имена.
 *
 * Работает по посту целиком, а не по файлу: правила нумерации чередуют
 * содержимое архива и файлы рядом с ним, поэтому номер видео, лежащего рядом
 * с архивом, зависит от того, сколько картинок оказалось внутри архива.
 */
@Singleton
internal class PreparePostFiles @Inject constructor(
    private val zipExtractor: ZipExtractor,
) {

    /**
     * @param downloaded файлы поста в том порядке, в котором они идут в посте.
     * @param postText текст поста: из него подбирается пароль к архивам.
     * @param flat true — всё в одной папке; false — содержимое архива в своей.
     */
    suspend fun prepare(
        downloaded: List<DownloadedFile>,
        postIndex: Int?,
        published: String?,
        postTitle: String?,
        postText: String?,
        workDir: File,
        flat: Boolean,
    ): PreparedPost {
        val locked = mutableListOf<File>()
        val archives = mutableListOf<ArchiveOutcome>()

        /** Общий список: файлы рядом с архивом и распакованное из архивов. */
        val entries = mutableListOf<PostFileEntry<SourceFile>>()

        val textSources = buildList {
            postText?.takeIf { it.isNotBlank() }?.let(::add)
            addAll(plainTexts(downloaded))
        }

        downloaded.forEachIndexed { position, item ->
            if (!item.isZip()) {
                /** Архив, не опознанный по имени, до распаковки не доходит вовсе. */
                entries += PostFileEntry(
                    fileName = item.fileName,
                    insideZip = false,
                    positionInPost = position,
                    payload = SourceFile(file = item.file, subDir = "", fromArchive = false),
                )
                return@forEachIndexed
            }

            val target = File(workDir, "zip_$position")

            when (val result = zipExtractor.extract(item.file, target, textSources)) {
                is ZipExtractResult.Success -> {
                    val subDir = if (flat) {
                        ""
                    } else {
                        DownloadFileName.folder(
                            postIndex = postIndex,
                            published = published,
                            title = postTitle,
                            zipName = item.fileName,
                            zipIndex = position + 1,
                        )
                    }

                    archives += ArchiveOutcome(
                        fileName = item.fileName,
                        unpacked = true,
                        candidates = 0,
                    )

                    /** Удача тоже должна быть видна: иначе «ни одного архива» и
                     * «все распакованы» в логе выглядят одинаково — никак. */
                    android.util.Log.i(
                        "KemonosBulk",
                        "zip unpacked: '${item.fileName}' -> ${result.files.size} files",
                    )

                    /** Содержимое уже на диске — сам архив больше никто не читает. */
                    runCatching { item.file.delete() }

                    result.files.forEachIndexed { inner, extracted ->
                        entries += PostFileEntry(
                            fileName = extracted.file.name,
                            insideZip = true,
                            /**
                             * Позиция внутри архива идёт после позиции самого
                             * архива в посте: два архива не должны перемешаться.
                             */
                            positionInPost = position * ARCHIVE_STRIDE + inner,
                            payload = SourceFile(
                                file = extracted.file,
                                subDir = subDir,
                                fromArchive = true,
                            ),
                        )
                    }
                }

                /** Пароль не подошёл или архив битый: отдаём как обычный файл. */
                is ZipExtractResult.PasswordNotFound,
                is ZipExtractResult.Failed,
                -> {
                    /** Без этого «архив не распакован» видно только по итогу в облаке. */
                    android.util.Log.w(
                        "KemonosBulk",
                        "zip kept packed: '${item.fileName}' — " + when (result) {
                            is ZipExtractResult.PasswordNotFound ->
                                "no password matched (${result.candidates} candidates)"

                            is ZipExtractResult.Failed -> "failed: ${result.message}"
                            else -> ""
                        },
                    )

                    archives += ArchiveOutcome(
                        fileName = item.fileName,
                        unpacked = false,
                        candidates = (result as? ZipExtractResult.PasswordNotFound)?.candidates ?: 0,
                    )

                    locked += item.file
                    entries += PostFileEntry(
                        fileName = item.fileName,
                        insideZip = false,
                        positionInPost = position,
                        payload = SourceFile(file = item.file, subDir = "", fromArchive = false),
                    )
                }
            }
        }

        val prepared = PostFileOrder.sort(entries).mapIndexed { index, entry ->
            PreparedFile(
                source = entry.payload.file,
                fileName = DownloadFileName.build(
                    postIndex = postIndex,
                    published = published,
                    title = postTitle,
                    fileIndex = index + 1,
                    originalName = entry.fileName,
                    url = entry.fileName,
                ),
                subDir = entry.payload.subDir,
                fromArchive = entry.payload.fromArchive,
            )
        }

        return PreparedPost(files = prepared, lockedArchives = locked, archives = archives)
    }

    private fun plainTexts(downloaded: List<DownloadedFile>): List<String> =
        downloaded.asSequence()
            .filter { it.fileName.substringAfterLast('.', "").equals("txt", ignoreCase = true) }
            /** Кодировка не объявлена: readText() принял бы Shift_JIS за UTF-8. */
            .mapNotNull { TextFiles.read(it.file) }
            .take(MAX_TEXT_FILES)
            .toList()

    private fun DownloadedFile.isZip(): Boolean =
        fileName.substringAfterLast('.', "").equals("zip", ignoreCase = true)

    private data class SourceFile(
        val file: File,
        val subDir: String,
        val fromArchive: Boolean,
    )

    private companion object {
        /**
         * Запас позиций на один архив: содержимое второго архива обязано идти
         * после содержимого первого, а не вперемешку.
         */
        const val ARCHIVE_STRIDE = 100_000
        const val MAX_TEXT_FILES = 5
    }
}

/** Скачанный файл поста до распаковки и переименования. */
internal data class DownloadedFile(
    val file: File,
    val fileName: String,
)

/** Извлечённый файл в порядке записей архива. */
internal typealias ArchiveEntry = ExtractedFile
