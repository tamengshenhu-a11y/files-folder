package su.afk.kemonos.vault.extract

import com.github.junrar.Archive
import com.github.junrar.exception.CrcErrorException
import com.github.junrar.exception.InitDeciphererFailedException
import com.github.junrar.exception.UnsupportedRarEncryptedException
import com.github.junrar.exception.UnsupportedRarV5Exception
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.FileHeader
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import su.afk.kemonos.vault.files.NaturalOrder

enum class ArchiveType { ZIP, RAR, SEVEN_Z }

/**
 * Where the contents go.
 *
 * In both layouts folders that wrap everything inside the archive
 * ("work.zip" holding only "work/…") are taken off, so the files are not
 * one folder deeper than they need to be.
 */
enum class Layout {
    /** Straight into the folder the archive sits in. */
    BARE,

    /** Into a new folder named like the archive, next to it. */
    SAME_NAME_FOLDER,
}

data class UnpackOptions(
    val layout: Layout = Layout.SAME_NAME_FOLDER,
    /** Also drop the folders inside the archive: every file lands in one folder. */
    val flatten: Boolean = false,
    /** Delete the archive (all of its volumes) once everything is written. */
    val deleteArchive: Boolean = false,
    /**
     * Name the files the way the downloader names a post's files:
     * `<post>_01.png`, `_02` … For "0012_20260824_title_02.zip" that is
     * "0012_20260824_title_01.png". Numbered in name order of the files in
     * the archive ([downloadStyleNames]). Implies one folder for all files:
     * the number already keeps that order.
     */
    val renameLikeDownloads: Boolean = false,
)

sealed interface UnpackResult {
    /**
     * @param written files written now.
     * @param skipped files that were already there with the same size.
     * @param password the password that opened it; "" when it had none.
     */
    data class Done(val written: Int, val skipped: Int, val target: File, val password: String) : UnpackResult

    /** Encrypted, and none of the candidates opened it. */
    data class NeedsPassword(val tried: Int) : UnpackResult

    /** A format this build cannot read, such as RAR5. */
    data class Unsupported(val reason: String) : UnpackResult

    data class Failed(val reason: String) : UnpackResult
}

/**
 * Unpacks ZIP, RAR (version 4) and 7z, with or without a password.
 *
 * A wrong password never leaves files behind: each candidate first has to
 * read one whole file through its checksum before anything is written, and
 * an error later on removes what this run already wrote. Files that are
 * already there are never overwritten.
 */
object Unpacker {

    fun typeOf(file: File): ArchiveType? {
        val name = file.name.lowercase()
        return when {
            name.endsWith(".zip") -> ArchiveType.ZIP
            name.endsWith(".7z") -> ArchiveType.SEVEN_Z
            name.endsWith(".rar") -> if (isLaterRarVolume(name)) null else ArchiveType.RAR
            else -> null
        }
    }

    /** "x.part2.rar", "x.part03.rar": opened through the first volume, not on their own. */
    fun isLaterRarVolume(name: String): Boolean {
        val number = RAR_PART.find(name.lowercase())?.groupValues?.get(1) ?: return false
        return number.trimStart('0').let { it.isNotEmpty() && it != "1" }
    }

    /** "0012_…_01.zip" -> "0012_…_01", "x.part1.rar" -> "x". */
    fun baseName(file: File): String {
        val withoutExt = file.name.substringBeforeLast('.')
        return RAR_PART_SUFFIX.replace(withoutExt, "").ifBlank { withoutExt }
    }

    fun targetFolder(archive: File, layout: Layout): File {
        val parent = archive.absoluteFile.parentFile ?: File(".")
        return when (layout) {
            Layout.BARE -> parent
            Layout.SAME_NAME_FOLDER -> File(parent, sanitizeSegment(baseName(archive)))
        }
    }

    /** RAR5 needs a different decoder; junrar only reads RAR4. */
    fun isRar5(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val head = ByteArray(RAR5_SIGNATURE.size)
            input.read(head) == head.size && head.contentEquals(RAR5_SIGNATURE)
        }
    }.getOrDefault(false)

    /**
     * Whether a password is needed. null when the file could not be read at all.
     * Cheap: headers only, and for 7z the start of the first entry.
     */
    fun isEncrypted(file: File): Boolean? {
        val type = typeOf(file) ?: return null
        if (type == ArchiveType.RAR && isRar5(file)) return null
        return when (type) {
            ArchiveType.ZIP -> runCatching {
                ZipFile(file).use { zip -> zip.fileHeaders.any { it.isEncrypted } }
            }.getOrNull()
            ArchiveType.RAR -> runCatching {
                Archive(file).use { rar -> rar.isEncrypted || rar.fileHeaders.any { it.isEncrypted } }
            }.fold(onSuccess = { it }, onFailure = { if (isPasswordProblem(it)) true else null })
            ArchiveType.SEVEN_Z -> runCatching {
                openSeven(file, "").use { seven ->
                    var entry = seven.nextEntry
                    while (entry != null && (entry.isDirectory || !entry.hasStream())) entry = seven.nextEntry
                    if (entry != null) seven.read()
                }
            }.fold(onSuccess = { false }, onFailure = { if (isPasswordProblem(it)) true else null })
        }
    }

    /**
     * @param candidates passwords to try in order. No password is always tried first.
     * @param progress called with (files done, files total) while writing.
     * @param cancelled polled between files; a cancelled run removes what it wrote.
     */
    fun unpack(
        archive: File,
        candidates: List<String>,
        options: UnpackOptions,
        progress: (Int, Int) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): UnpackResult {
        if (!archive.isFile) return UnpackResult.Failed("ファイルが見つかりません")
        val type = typeOf(archive) ?: return UnpackResult.Unsupported("対応していない形式です")
        if (type == ArchiveType.RAR && isRar5(archive)) return UnpackResult.Unsupported(RAR5_MESSAGE)

        val tries = (listOf("") + candidates.map { it.trim() }.filter { it.isNotEmpty() }).distinct()
        var lastError: String? = null
        for (password in tries) {
            if (cancelled()) return UnpackResult.Failed(CANCELLED)
            val reader = try {
                open(archive, type, password)
            } catch (error: Throwable) {
                if (error is UnsupportedRarV5Exception) return UnpackResult.Unsupported(RAR5_MESSAGE)
                if (!isPasswordProblem(error) && password.isEmpty()) lastError = describe(error)
                continue
            }
            val outcome = reader.use {
                if (!reader.verify()) WriteOutcome.WrongPassword
                else write(archive, reader, options, password, progress, cancelled)
            }
            when (outcome) {
                is WriteOutcome.Written -> {
                    if (options.deleteArchive) deleteVolumes(archive)
                    return UnpackResult.Done(outcome.written, outcome.skipped, outcome.target, password)
                }
                is WriteOutcome.WrongPassword -> Unit
                is WriteOutcome.Error -> return UnpackResult.Failed(outcome.message)
            }
        }

        if (isEncrypted(archive) == true) return UnpackResult.NeedsPassword(tries.size - 1)
        return UnpackResult.Failed(lastError ?: "読み取れませんでした（壊れている可能性があります）")
    }

    // ---- writing --------------------------------------------------------------------------

    private sealed interface WriteOutcome {
        data class Written(val written: Int, val skipped: Int, val target: File) : WriteOutcome
        data object WrongPassword : WriteOutcome
        data class Error(val message: String) : WriteOutcome
    }

    private fun write(
        archive: File,
        reader: ArchiveReader,
        options: UnpackOptions,
        password: String,
        progress: (Int, Int) -> Unit,
        cancelled: () -> Boolean,
    ): WriteOutcome {
        val target = targetFolder(archive, options.layout)
        /** Numbering follows the full paths, so it is planned before any flattening. */
        val planned = planPaths(reader.files().map { it.name }, options.flatten && !options.renameLikeDownloads)
        if (planned.isEmpty()) return WriteOutcome.Error("中身が空です")
        val plan = if (options.renameLikeDownloads) downloadStyleNames(planned, baseName(archive)) else planned
        val sizes = reader.files().associate { it.name to it.size }

        val createdFiles = mutableListOf<File>()
        val createdDirs = mutableListOf<File>()
        fun ensureDir(dir: File) {
            val missing = generateSequence(dir.absoluteFile) { it.parentFile }.takeWhile { !it.exists() }.toList()
            if (dir.mkdirs() || dir.isDirectory) createdDirs += missing
        }
        fun rollback() {
            createdFiles.forEach { it.delete() }
            createdDirs.sortedByDescending { it.path.length }.forEach { dir ->
                if (dir.isDirectory && dir.list().isNullOrEmpty()) dir.delete()
            }
        }

        val claimed = mutableSetOf<String>()
        val archivePath = archive.absoluteFile.canonicalPath
        var written = 0
        var skipped = 0
        var done = 0

        return try {
            ensureDir(target)
            reader.extract { name, writeTo ->
                if (cancelled()) throw CancelledException()
                val relative = plan[name] ?: return@extract
                val wanted = File(target, relative)
                wanted.parentFile?.let(::ensureDir)
                val size = sizes[name] ?: -1L
                val wantedPath = wanted.canonicalPath
                if (wanted.isFile && size >= 0 && wanted.length() == size &&
                    wantedPath != archivePath && wantedPath !in claimed
                ) {
                    claimed += wantedPath
                    skipped++
                } else {
                    val out = uniqueFile(wanted, claimed, archivePath)
                    val partial = File(out.parentFile, out.name + PARTIAL_SUFFIX)
                    createdFiles += partial
                    FileOutputStream(partial).use(writeTo)
                    if (!partial.renameTo(out)) {
                        partial.copyTo(out, overwrite = false)
                        partial.delete()
                    }
                    createdFiles.remove(partial)
                    createdFiles += out
                    claimed += out.canonicalPath
                    written++
                }
                done++
                progress(done, plan.size)
            }
            WriteOutcome.Written(written, skipped, target)
        } catch (cancel: CancelledException) {
            rollback()
            WriteOutcome.Error(CANCELLED)
        } catch (error: Throwable) {
            rollback()
            /**
             * With a password, a broken stream half-way is how a wrong key that
             * slipped past the check shows up (ZipCrypto's one-byte check lets
             * one in 256 through). Try the next candidate instead of giving up.
             */
            if (isOutOfSpace(error)) WriteOutcome.Error(describe(error))
            else if (password.isNotEmpty() || isPasswordProblem(error)) WriteOutcome.WrongPassword
            else WriteOutcome.Error(describe(error))
        }
    }

    /**
     * Entry name -> path relative to the target folder, in the order of
     * [entryNames] (the archive's own order: `associate` keeps it).
     *
     * Junk that archivers add on their own (__MACOSX, .DS_Store, Thumbs.db) is
     * left out. Folders that wrap every file are peeled off one by one.
     */
    fun planPaths(entryNames: List<String>, flatten: Boolean): Map<String, String> {
        val split = entryNames.mapNotNull { name ->
            val parts = name.replace('\\', '/').split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "." }
            if (parts.isEmpty() || parts.any { it == ".." }) return@mapNotNull null
            if (parts.any { it.equals("__MACOSX", ignoreCase = true) }) return@mapNotNull null
            if (JUNK.any { parts.last().equals(it, ignoreCase = true) }) return@mapNotNull null
            name to parts.map(::sanitizeSegment)
        }
        if (split.isEmpty()) return emptyMap()

        var paths = split
        while (paths.all { it.second.size >= 2 } && paths.map { it.second.first() }.distinct().size == 1) {
            paths = paths.map { (name, parts) -> name to parts.drop(1) }
        }

        return paths.associate { (name, parts) ->
            name to if (flatten) parts.last() else parts.joinToString("/")
        }
    }

    /**
     * Renames the planned files the way the downloader names a post's own
     * files: `<post>_01.<ext>`, `_02` … For "0012_20260824_title_02.zip" the
     * post part is "0012_20260824_title" (the archive's own number goes); an
     * archive not named by the downloader keeps its whole name as the start.
     *
     * The files are first put in name order (A to Z, numbers as numbers so
     * "2.png" comes before "10.png", letters without case; by their path in
     * the archive, so the files of one folder stay together) and numbered in
     * that order. Junk and folders take no number. All land in one folder.
     *
     * Two digits at least, like the downloader; more when there are more
     * files, so "_100" does not sort between "_10" and "_11".
     */
    fun downloadStyleNames(plan: Map<String, String>, base: String): Map<String, String> {
        val prefix = postPrefixOf(sanitizeSegment(base))
        val ordered = plan.entries.sortedWith { a, b -> NaturalOrder.compare(a.value, b.value) }
        val width = maxOf(2, ordered.size.toString().length)
        return ordered.withIndex().associate { (index, entry) ->
            val relative = entry.value
            val leaf = relative.substringAfterLast('/')
            val ext = leaf.substringAfterLast('.', missingDelimiterValue = "")
                .takeIf { it.isNotEmpty() && it != leaf && it.length <= 8 && it.all(Char::isLetterOrDigit) }
            val number = (index + 1).toString().padStart(width, '0')
            entry.key to if (ext == null) "${prefix}_$number" else "${prefix}_$number.$ext"
        }
    }

    /**
     * "0012_20260824_title_02" (a downloaded archive: post number, date,
     * title, the archive's number in the post) -> "0012_20260824_title".
     * Any other name stays whole.
     */
    fun postPrefixOf(base: String): String = DOWNLOAD_NAME.matchEntire(base)?.groupValues?.get(1) ?: base

    private val DOWNLOAD_NAME = Regex("""(\d+_\d{8}_.+)_\d+""")

    private fun uniqueFile(wanted: File, claimed: Set<String>, archivePath: String): File {
        fun free(file: File): Boolean {
            val path = file.canonicalPath
            return !file.exists() && path !in claimed && path != archivePath
        }
        if (free(wanted)) return wanted
        val dot = wanted.name.lastIndexOf('.')
        val base = if (dot > 0) wanted.name.substring(0, dot) else wanted.name
        val ext = if (dot > 0) wanted.name.substring(dot) else ""
        var n = 2
        while (true) {
            val candidate = File(wanted.parentFile, "$base ($n)$ext")
            if (free(candidate)) return candidate
            n++
        }
    }

    /** All volumes of "x.part1.rar", or just the archive. */
    fun volumesOf(archive: File): List<File> {
        if (!RAR_PART.containsMatchIn(archive.name.lowercase())) return listOf(archive)
        val prefix = RAR_PART_SUFFIX.replace(archive.name.substringBeforeLast('.'), "")
        return archive.absoluteFile.parentFile?.listFiles().orEmpty().filter { sibling ->
            sibling.isFile && RAR_PART.containsMatchIn(sibling.name.lowercase()) &&
                RAR_PART_SUFFIX.replace(sibling.name.substringBeforeLast('.'), "") == prefix
        }.ifEmpty { listOf(archive) }
    }

    private fun deleteVolumes(archive: File) {
        volumesOf(archive).forEach { it.delete() }
    }

    /** Characters Android's shared storage refuses in a file name. */
    fun sanitizeSegment(segment: String): String =
        segment.replace(FORBIDDEN, "_").trim().trimEnd('.').ifBlank { "_" }.take(MAX_SEGMENT)

    // ---- readers --------------------------------------------------------------------------

    private class FileInfo(val name: String, val size: Long)

    private interface ArchiveReader : Closeable {
        fun files(): List<FileInfo>

        /** Reads one whole file so a key or checksum error shows up now, not mid-way. */
        fun verify(): Boolean

        /** Calls [sink] once per file with a way to copy that file's bytes out. */
        fun extract(sink: (name: String, writeTo: (OutputStream) -> Unit) -> Unit)
    }

    private fun open(file: File, type: ArchiveType, password: String): ArchiveReader = when (type) {
        ArchiveType.ZIP -> ZipReader(file, password)
        ArchiveType.RAR -> RarReader(file, password)
        ArchiveType.SEVEN_Z -> SevenReader(file, password)
    }

    private class ZipReader(file: File, password: String) : ArchiveReader {
        /**
         * Latin-1 maps every byte to one char, so names without the UTF-8 flag
         * can be turned back into their bytes and decoded properly: archives
         * made on Japanese Windows store names in Shift_JIS.
         */
        private val zip = ZipFile(file).apply {
            charset = Charsets.ISO_8859_1
            if (password.isNotEmpty()) setPassword(password.toCharArray())
        }
        private val headers: List<Pair<String, FileHeader>> = zip.fileHeaders
            .filter { !it.isDirectory }
            .map { header -> decodeName(header) to header }

        /** zip4j applies a set charset to every name, flagged UTF-8 or not, so both go through bytes. */
        private fun decodeName(header: FileHeader): String {
            val bytes = header.fileName.toByteArray(Charsets.ISO_8859_1)
            return if (header.isFileNameUTF8Encoded) String(bytes, Charsets.UTF_8) else NameDecoder.decode(bytes)
        }

        override fun files() = headers.map { (name, header) -> FileInfo(name, header.uncompressedSize) }

        override fun verify(): Boolean {
            val smallest = headers.minByOrNull { it.second.uncompressedSize } ?: return false
            return runCatching {
                zip.getInputStream(smallest.second).use { it.copyTo(Discard, BUFFER) }
            }.isSuccess
        }

        override fun extract(sink: (String, (OutputStream) -> Unit) -> Unit) {
            headers.forEach { (name, header) ->
                sink(name) { out -> zip.getInputStream(header).use { it.copyTo(out, BUFFER) } }
            }
        }

        override fun close() = zip.close()
    }

    private class RarReader(file: File, password: String) : ArchiveReader {
        private val rar = Archive(file, password.ifEmpty { null })
        private val headers = rar.fileHeaders.filter { !it.isDirectory }

        override fun files() = headers.map { FileInfo(it.fileName, it.fullUnpackSize) }

        override fun verify(): Boolean {
            /**
             * A solid archive decodes as one stream: a later file cannot be read
             * on its own (it fails its CRC, which reads as a wrong password).
             * There the first file is the one to try.
             */
            val probe = if (rar.mainHeader?.isSolid == true) headers.firstOrNull() else headers.minByOrNull { it.fullUnpackSize }
            if (probe == null) return false
            return runCatching { rar.extractFile(probe, Discard) }.isSuccess
        }

        override fun extract(sink: (String, (OutputStream) -> Unit) -> Unit) {
            headers.forEach { header ->
                sink(header.fileName) { out -> rar.extractFile(header, out) }
            }
        }

        override fun close() = rar.close()
    }

    /**
     * 7z is read front to back: a solid block cannot be entered in the middle.
     * Each pass opens the file again, which also re-checks the password.
     */
    private class SevenReader(private val file: File, private val password: String) : ArchiveReader {
        private val listing = openSeven(file, password).use { seven ->
            seven.entries.filter { !it.isDirectory && it.hasStream() }.map { FileInfo(it.name, it.size) }
        }

        override fun files() = listing

        override fun verify(): Boolean = runCatching {
            openSeven(file, password).use { seven ->
                var entry = seven.nextEntry
                while (entry != null && (entry.isDirectory || !entry.hasStream())) entry = seven.nextEntry
                if (entry != null) {
                    val buffer = ByteArray(BUFFER)
                    while (seven.read(buffer) >= 0) Unit
                }
            }
        }.isSuccess

        override fun extract(sink: (String, (OutputStream) -> Unit) -> Unit) {
            openSeven(file, password).use { seven ->
                val buffer = ByteArray(BUFFER)
                var entry = seven.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.hasStream()) {
                        sink(entry.name) { out ->
                            while (true) {
                                val read = seven.read(buffer)
                                if (read < 0) break
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    entry = seven.nextEntry
                }
            }
        }

        override fun close() = Unit
    }

    private fun openSeven(file: File, password: String): SevenZFile {
        val builder = SevenZFile.builder().setFile(file)
        if (password.isNotEmpty()) builder.setPassword(password.toCharArray())
        return builder.get()
    }

    /** The phone is full: no password will help, so no candidate is tried (each would write everything again). */
    fun isOutOfSpace(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            val text = current.message.orEmpty()
            if (text.contains("ENOSPC") || text.contains("No space left", ignoreCase = true)) return true
            current = current.cause
        }
        return false
    }

    fun isPasswordProblem(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is PasswordRequiredException ||
                current is CrcErrorException ||
                current is UnsupportedRarEncryptedException ||
                current is InitDeciphererFailedException ||
                (current is ZipException && current.type in ZIP_PASSWORD_TYPES) ||
                current.message?.contains("password", ignoreCase = true) == true
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun describe(error: Throwable): String = error.message?.take(200) ?: error.javaClass.simpleName

    private val ZIP_PASSWORD_TYPES = setOf(
        ZipException.Type.WRONG_PASSWORD,
        ZipException.Type.CHECKSUM_MISMATCH,
    )

    private class CancelledException : RuntimeException()

    private object Discard : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    /** "Rar!\x1A\x07\x01\x00" */
    private val RAR5_SIGNATURE = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
    private val RAR_PART = Regex("""\.part(\d+)\.rar$""")
    private val RAR_PART_SUFFIX = Regex("""\.part\d+$""", RegexOption.IGNORE_CASE)
    private val FORBIDDEN = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val JUNK = listOf(".DS_Store", "Thumbs.db", "desktop.ini")
    private const val MAX_SEGMENT = 180
    private const val BUFFER = 64 * 1024
    private const val CANCELLED = "中止しました"
    private const val RAR5_MESSAGE = "RAR5 形式にはまだ対応していません"
    const val PARTIAL_SUFFIX = ".unpacking"
}

/** File names in archives without a declared encoding: UTF-8 when valid, otherwise Shift_JIS. */
object NameDecoder {
    private val SHIFT_JIS: Charset = runCatching { Charset.forName("windows-31j") }
        .recoverCatching { Charset.forName("Shift_JIS") }
        .getOrDefault(Charsets.ISO_8859_1)

    fun decode(bytes: ByteArray): String {
        val utf8 = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            utf8.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, SHIFT_JIS)
        }
    }
}
