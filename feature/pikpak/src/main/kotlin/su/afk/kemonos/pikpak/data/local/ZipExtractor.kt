package su.afk.kemonos.pikpak.data.local

import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.FileHeader
import su.afk.kemonos.utils.DispatcherProvider
import su.afk.kemonos.utils.download.TextFiles
import su.afk.kemonos.utils.download.ZipPasswordCandidates
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext

/** Один файл, извлечённый из архива. */
internal data class ExtractedFile(
    val file: File,

    /** Путь внутри архива: по нему сохраняется исходный порядок. */
    val entryName: String,
)

internal sealed interface ZipExtractResult {

    data class Success(val files: List<ExtractedFile>) : ZipExtractResult

    /**
     * Архив зашифрован, и ни один кандидат не подошёл.
     *
     * @param candidates сколько их было. Ноль означает не «пароль не тот», а
     *        «пароль негде было взять» — это разные поломки.
     */
    data class PasswordNotFound(val candidates: Int) : ZipExtractResult

    data class Failed(val message: String?) : ZipExtractResult
}

/**
 * Распаковка архива поста.
 *
 * Пароль в таких постах пишут рядом со ссылкой, поэтому подбираем его из
 * текста поста и из текстовых файлов — сначала из тех, что лежат в архиве
 * незашифрованными, затем из принесённых снаружи.
 */
@Singleton
internal class ZipExtractor @Inject constructor(
    private val dispatchers: DispatcherProvider,
) {

    suspend fun extract(
        archive: File,
        target: File,
        textSources: List<String>,
    ): ZipExtractResult = withContext(dispatchers.io) {
        runCatching {
            ZipFile(archive).use { zip ->
                val password = if (zip.isEncrypted) {
                    val candidates = ZipPasswordCandidates.from(readableTexts(zip) + textSources)

                    findPassword(zip, candidates)
                        ?: return@withContext ZipExtractResult.PasswordNotFound(candidates.size)
                } else {
                    null
                }

                password?.let { zip.setPassword(it.toCharArray()) }

                target.mkdirs()
                zip.extractAll(target.absolutePath)

                ZipExtractResult.Success(collectExtracted(zip, target))
            }
        }.getOrElse { error ->
            ZipExtractResult.Failed(error.message)
        }
    }

    /**
     * Подбор пароля.
     *
     * Проверяем распаковкой одной записи: заголовок архива правильность пароля
     * не подтверждает, ошибка вылезает только при чтении данных.
     */
    private fun findPassword(zip: ZipFile, candidates: List<String>): String? {
        /**
         * Пробовать надо на записи, в которой есть байты.
         *
         * У пустой чтение возвращает «конец» сразу, не притронувшись к
         * расшифровке, и подходящим выглядит любой пароль — включая первый
         * попавшийся. Распаковка потом падала целиком.
         */
        val probe = zip.fileHeaders
            .filterNot { it.isDirectory }
            .filter { it.uncompressedSize > 0 }
            .minByOrNull { it.uncompressedSize }
            ?: return null

        return candidates.firstOrNull { candidate ->
            runCatching {
                zip.setPassword(candidate.toCharArray())
                zip.getInputStream(probe).use { stream ->
                    /** Читаем хоть что-то: неверный пароль падает именно здесь. */
                    stream.read(ByteArray(PROBE_BYTES))
                }
                true
            }.getOrDefault(false)
        }
    }

    /** Текстовые записи, которые читаются без пароля: иногда пароль лежит в них. */
    private fun readableTexts(zip: ZipFile): List<String> =
        zip.fileHeaders
            .asSequence()
            .filterNot { it.isDirectory }
            .filter { it.fileName.substringAfterLast('.', "").equals("txt", ignoreCase = true) }
            .filterNot { it.isEncrypted }
            .mapNotNull { header ->
                runCatching {
                    zip.getInputStream(header).use { TextFiles.decode(it.readBytes()) }
                }.getOrNull()
            }
            .take(MAX_TEXT_ENTRIES)
            .toList()

    /**
     * Файлы на диске в порядке записей архива.
     *
     * Порядок важен: внутри своей группы файлы нумеруются так, как идут в архиве.
     */
    private fun collectExtracted(zip: ZipFile, target: File): List<ExtractedFile> =
        zip.fileHeaders
            .filterNot(FileHeader::isDirectory)
            .mapNotNull { header ->
                val file = File(target, header.fileName)
                file.takeIf { it.isFile }?.let { ExtractedFile(file = it, entryName = header.fileName) }
            }

    private companion object {
        const val PROBE_BYTES = 16
        const val MAX_TEXT_ENTRIES = 5
    }
}
