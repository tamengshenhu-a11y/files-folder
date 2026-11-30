package su.afk.kemonos.pawchive.archive

import com.github.junrar.Archive
import com.github.junrar.exception.CrcErrorException
import com.github.junrar.exception.InitDeciphererFailedException
import com.github.junrar.exception.UnsupportedRarEncryptedException
import net.lingala.zip4j.ZipFile
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import su.afk.kemonos.utils.download.TextFiles
import su.afk.kemonos.utils.download.ZipPasswordCandidates
import java.io.File
import java.io.FileOutputStream

/**
 * Распаковка ZIP, RAR и 7z.
 *
 * Пароли только те, что уже лежат в тексте поста или в txt рядом.
 * Пустой пароль пробуется тоже: часть архивов помечена как закрытая, а пароля нет.
 * Ни один кандидат никуда не отправляется.
 */
object PawArchiveExtractor {

    fun extract(
        archive: File,
        texts: List<String>,
        deleteArchive: Boolean,
        extraPasswords: List<String> = emptyList(),
    ): ExtractOutcome {
        if (!archive.isFile) return ExtractOutcome.Failed("missing")
        val kind = kindOf(archive) ?: return ExtractOutcome.Skipped
        val target = archive.parentFile ?: return ExtractOutcome.Failed("no folder")
        val candidates = (listOf("") + extraPasswords + ZipPasswordCandidates.from(texts + textsBeside(target, archive)))
            .distinct()
        val password = candidates.firstOrNull { probe(archive, kind, it) }
        if (password == null) {
            return if (isEncrypted(archive, kind) == true) {
                ExtractOutcome.PasswordNeeded(candidates.size - 1)
            } else {
                ExtractOutcome.Failed("could not open")
            }
        }
        val used = password ?: ""
        val written = runCatching { unpack(archive, kind, target, used) }.getOrElse {
            return ExtractOutcome.Failed(it.message)
        }
        if (written <= 0) return ExtractOutcome.Failed("empty")
        if (deleteArchive) archive.delete()
        return ExtractOutcome.Extracted(written, used.isNotEmpty())
    }

    private fun textsBeside(folder: File, archive: File): List<String> =
        folder.listFiles().orEmpty()
            .filter { it.isFile && it != archive && it.extension.equals("txt", true) }
            .mapNotNull { TextFiles.read(it) }

    private fun openSeven(file: File, password: String): SevenZFile =
        if (password.isEmpty()) {
            SevenZFile(file)
        } else {
            SevenZFile.builder().setFile(file).setPassword(password).get()
        }

    private fun kindOf(file: File): ArchiveKind? = when (file.extension.lowercase()) {
        "zip" -> ArchiveKind.ZIP
        "rar" -> ArchiveKind.RAR
        "7z" -> ArchiveKind.SEVEN_Z
        else -> null
    }

    private fun isEncrypted(file: File, kind: ArchiveKind): Boolean? = when (kind) {
        ArchiveKind.ZIP -> runCatching { ZipFile(file).use { it.isEncrypted } }.getOrNull()
        ArchiveKind.RAR -> runCatching {
            Archive(file).use { it.isEncrypted || it.isPasswordProtected() }
        }.fold(onSuccess = { it }, onFailure = { if (passwordProblem(it)) true else null })
        ArchiveKind.SEVEN_Z -> runCatching {
            openSeven(file, "").use { seven ->
                val entry = seven.nextEntry ?: return@use
                if (!entry.isDirectory) seven.read()
            }
        }.fold(onSuccess = { false }, onFailure = { if (passwordProblem(it)) true else null })
    }

    private fun passwordProblem(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is PasswordRequiredException ||
                current is CrcErrorException ||
                current is UnsupportedRarEncryptedException ||
                current is InitDeciphererFailedException ||
                current.message?.contains("password", ignoreCase = true) == true
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun probe(file: File, kind: ArchiveKind, password: String): Boolean = runCatching {
        when (kind) {
            ArchiveKind.ZIP -> ZipFile(file).use { zip ->
                if (!zip.isEncrypted) return@use true
                if (password.isEmpty()) return@use false
                zip.setPassword(password.toCharArray())
                val header = zip.fileHeaders.firstOrNull { !it.isDirectory && it.uncompressedSize > 0 }
                    ?: return@use false
                zip.getInputStream(header).use { it.read() }
                true
            }
            ArchiveKind.RAR -> Archive(file, password.ifEmpty { null }).use { archive ->
                val header = archive.nextFileHeader() ?: return@use false
                archive.extractFile(header, Discard)
                true
            }
            ArchiveKind.SEVEN_Z -> openSeven(file, password).use { seven ->
                val entry = seven.nextEntry ?: return@use false
                if (!entry.isDirectory) {
                    val buffer = ByteArray(64)
                    seven.read(buffer)
                }
                true
            }
        }
    }.getOrDefault(false)

    private fun unpack(file: File, kind: ArchiveKind, folder: File, password: String): Int = when (kind) {
        ArchiveKind.ZIP -> ZipFile(file).use { zip ->
            if (password.isNotEmpty()) zip.setPassword(password.toCharArray())
            var count = 0
            zip.fileHeaders.forEach { header ->
                val out = safeChild(folder, header.fileName) ?: return@forEach
                if (out.canonicalPath == file.canonicalPath) return@forEach
                if (header.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    zip.getInputStream(header).use { input ->
                        FileOutputStream(out).use { input.copyTo(it) }
                    }
                    count++
                }
            }
            count
        }
        ArchiveKind.RAR -> Archive(file, password.ifEmpty { null }).use { archive ->
            var count = 0
            var header = archive.nextFileHeader()
            while (header != null) {
                val out = safeChild(folder, header.fileName)
                if (out != null && out.canonicalPath != file.canonicalPath && !header.isDirectory) {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { archive.extractFile(header, it) }
                    count++
                }
                header = archive.nextFileHeader()
            }
            count
        }
        ArchiveKind.SEVEN_Z -> openSeven(file, password).use { seven ->
            var count = 0
            var entry = seven.nextEntry
            val buffer = ByteArray(8192)
            while (entry != null) {
                val out = safeChild(folder, entry.name)
                if (out != null && out.canonicalPath != file.canonicalPath && !entry.isDirectory) {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { output ->
                        while (true) {
                            val read = seven.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                    count++
                }
                entry = seven.nextEntry
            }
            count
        }
    }

    private fun safeChild(root: File, entryName: String): File? {
        val cleaned = entryName.replace('\\', '/').trimStart('/')
        if (cleaned.isBlank() || cleaned.split('/').any { it == ".." || it.isBlank() }) return null
        val rootPath = root.canonicalFile
        val out = File(rootPath, cleaned)
        val outPath = out.canonicalFile
        val prefix = rootPath.path + File.separator
        if (outPath.path != rootPath.path && !outPath.path.startsWith(prefix)) return null
        return out
    }

    private enum class ArchiveKind { ZIP, RAR, SEVEN_Z }

    private object Discard : java.io.OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
}

sealed interface ExtractOutcome {
    data class Extracted(val files: Int, val usedPassword: Boolean) : ExtractOutcome
    data class PasswordNeeded(val tried: Int) : ExtractOutcome
    data object Skipped : ExtractOutcome
    data class Failed(val message: String?) : ExtractOutcome
}
