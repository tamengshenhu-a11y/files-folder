package su.afk.kemonos.vault.crypto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import javax.crypto.Cipher

/**
 * What is known about a file without reading its content: kept encrypted in
 * the file itself, next to a small picture for the lists.
 */
@Serializable
data class VaultMeta(
    val name: String,
    val size: Long,
    /** When it was downloaded or unpacked (ms), as Browse shows and sorts it. */
    val modified: Long,
    val mime: String? = null,
    /** Archives: whether it asked for a password when it was uploaded (the lock mark in lists). */
    val locked: Boolean? = null,
)

/**
 * The encrypted file format ("PVF1"). Every file the app puts on Drive is in
 * it; nothing is uploaded any other way ([su.afk.kemonos.vault.drive.EncryptedUpload]).
 *
 * ```
 * header   64 bytes, in the clear but authenticated (AAD of the meta block)
 *   0  "PVF1"            4
 *   4  version = 1       1
 *   5  flags             1   bit 0: a thumbnail follows the meta
 *   6  reserved          2
 *   8  segment size      4   plain bytes per segment
 *   12 plain size        8
 *   20 salt             32   per file: the file's keys = HKDF(master, salt)
 *   52 nonce prefix      7
 *   59 meta length       4   bytes of the sealed meta block
 *   63 reserved          1
 * meta     AES-256-GCM(metaKey, zero nonce, [json length][json][thumbnail])
 * content  segment i = AES-256-GCM(contentKey, prefix ‖ i ‖ last, plain[i])
 * ```
 *
 * Segments make the file readable at any offset (a video player seeking, a
 * picture decoded as it streams) and an upload resumable, without holding the
 * whole file. The segment number and the "last" flag are in the nonce, so
 * segments cannot be reordered, dropped or cut off without the tag failing.
 * The file's own keys are never used for another file (fresh salt), so the
 * fixed meta nonce is safe.
 */
object VaultFormat {
    val MAGIC = byteArrayOf('P'.code.toByte(), 'V'.code.toByte(), 'F'.code.toByte(), '1'.code.toByte())
    const val VERSION: Byte = 1
    const val HEADER_SIZE = 64
    const val DEFAULT_SEGMENT = 256 * 1024
    const val SALT_BYTES = 32
    const val PREFIX_BYTES = 7
    private const val FLAG_THUMB = 1
    /** A meta block this big is not one of ours: refuse it before allocating. */
    const val MAX_META = 4 * 1024 * 1024

    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun segmentCount(plainSize: Long, segment: Int): Long =
        if (plainSize <= 0L) 1L else (plainSize + segment - 1) / segment

    fun cipherSize(plainSize: Long, segment: Int, metaLength: Int): Long =
        HEADER_SIZE + metaLength + plainSize + Primitives.TAG_BYTES * segmentCount(plainSize, segment)

    /** Whether [head] starts like one of these files. */
    fun looksLike(head: ByteArray): Boolean =
        head.size >= HEADER_SIZE && head.copyOfRange(0, 4).contentEquals(MAGIC) && head[4] == VERSION

    internal fun contentNonce(prefix: ByteArray, index: Long, last: Boolean): ByteArray {
        val nonce = ByteArray(Primitives.NONCE_BYTES)
        System.arraycopy(prefix, 0, nonce, 0, PREFIX_BYTES)
        nonce[7] = (index ushr 24).toByte()
        nonce[8] = (index ushr 16).toByte()
        nonce[9] = (index ushr 8).toByte()
        nonce[10] = index.toByte()
        nonce[11] = if (last) 1 else 0
        return nonce
    }

    internal class FileKeys(master: MasterKey, salt: ByteArray) {
        val content: ByteArray = master.derive("pawvault file content v1", salt)
        val meta: ByteArray = master.derive("pawvault file meta v1", salt)
    }

    /** The parsed 64-byte header. */
    class Header(
        val flags: Int,
        val segment: Int,
        val plainSize: Long,
        val salt: ByteArray,
        val prefix: ByteArray,
        val metaLength: Int,
        val raw: ByteArray,
    ) {
        val hasThumb: Boolean get() = flags and FLAG_THUMB != 0
        val contentStart: Long get() = (HEADER_SIZE + metaLength).toLong()
        val cipherSize: Long get() = cipherSize(plainSize, segment, metaLength)

        companion object {
            fun parse(bytes: ByteArray): Header {
                if (!looksLike(bytes)) throw VaultFormatException("not a vault file")
                val b = ByteBuffer.wrap(bytes, 0, HEADER_SIZE)
                b.position(5)
                val flags = b.get().toInt() and 0xFF
                b.position(8)
                val segment = b.int
                val plain = b.long
                val salt = ByteArray(SALT_BYTES).also { b.get(it) }
                val prefix = ByteArray(PREFIX_BYTES).also { b.get(it) }
                val meta = b.int
                if (segment !in 1024..(64 * 1024 * 1024)) throw VaultFormatException("segment size")
                if (plain < 0) throw VaultFormatException("size")
                if (meta !in Primitives.TAG_BYTES..MAX_META) throw VaultFormatException("meta size")
                return Header(flags, segment, plain, salt, prefix, meta, bytes.copyOfRange(0, HEADER_SIZE))
            }

            internal fun build(flags: Int, segment: Int, plainSize: Long, salt: ByteArray, prefix: ByteArray, metaLength: Int): ByteArray {
                val b = ByteBuffer.allocate(HEADER_SIZE)
                b.put(MAGIC).put(VERSION).put(flags.toByte()).put(0).put(0)
                b.putInt(segment).putLong(plainSize).put(salt).put(prefix).putInt(metaLength).put(0)
                return b.array()
            }
        }
    }

    internal fun metaPlain(meta: VaultMeta, thumbnail: ByteArray?): ByteArray {
        val text = json.encodeToString(VaultMeta.serializer(), meta).toByteArray(Charsets.UTF_8)
        val thumb = thumbnail ?: ByteArray(0)
        return ByteBuffer.allocate(4 + text.size + thumb.size).putInt(text.size).put(text).put(thumb).array()
    }

    internal fun flagsFor(thumbnail: ByteArray?): Int = if (thumbnail != null && thumbnail.isNotEmpty()) FLAG_THUMB else 0
}

class VaultFormatException(message: String) : IOException(message)

/** Turns plain bytes into the vault format. */
class VaultEncryptor(private val master: MasterKey) {

    /**
     * Writes [input] (exactly [plainSize] bytes) encrypted to [output].
     * @return bytes written.
     */
    fun encrypt(
        input: InputStream,
        plainSize: Long,
        meta: VaultMeta,
        thumbnail: ByteArray?,
        output: OutputStream,
        segment: Int = VaultFormat.DEFAULT_SEGMENT,
        progress: (Long) -> Unit = {},
    ): Long {
        val salt = Primitives.randomBytes(VaultFormat.SALT_BYTES)
        val prefix = Primitives.randomBytes(VaultFormat.PREFIX_BYTES)
        val keys = VaultFormat.FileKeys(master, salt)
        val metaPlain = VaultFormat.metaPlain(meta, thumbnail)
        val metaLength = metaPlain.size + Primitives.TAG_BYTES
        val header = VaultFormat.Header.build(VaultFormat.flagsFor(thumbnail), segment, plainSize, salt, prefix, metaLength)
        val sealedMeta = Primitives.seal(keys.meta, ByteArray(Primitives.NONCE_BYTES), metaPlain, header)
        output.write(header)
        output.write(sealedMeta)
        var written = (header.size + sealedMeta.size).toLong()

        val count = VaultFormat.segmentCount(plainSize, segment)
        val buffer = ByteArray(segment)
        var done = 0L
        for (index in 0 until count) {
            val want = minOf(segment.toLong(), plainSize - done).toInt()
            readFully(input, buffer, want)
            val last = index == count - 1
            val cipher = Primitives.gcm(Cipher.ENCRYPT_MODE, keys.content, VaultFormat.contentNonce(prefix, index, last))
            val sealed = cipher.doFinal(buffer, 0, want)
            output.write(sealed)
            written += sealed.size
            done += want
            progress(done)
        }
        if (input.read() != -1) throw IOException("the file grew while it was being encrypted")
        return written
    }

    fun encryptFile(
        source: File,
        target: File,
        meta: VaultMeta,
        thumbnail: ByteArray?,
        segment: Int = VaultFormat.DEFAULT_SEGMENT,
        progress: (Long) -> Unit = {},
    ): Long {
        val size = source.length()
        return source.inputStream().buffered(1 shl 16).use { input ->
            target.outputStream().buffered(1 shl 16).use { output ->
                encrypt(input, size, meta, thumbnail, output, segment, progress)
            }
        }
    }

    fun encryptBytes(plain: ByteArray, meta: VaultMeta, thumbnail: ByteArray? = null, segment: Int = VaultFormat.DEFAULT_SEGMENT): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        encrypt(plain.inputStream(), plain.size.toLong(), meta, thumbnail, out, segment)
        return out.toByteArray()
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n < 0) throw EOFException("the file shrank while it was being encrypted")
            read += n
        }
    }
}

/** Bytes that can be read at any position: a local copy, or ranges asked of Drive. */
interface ByteSource : AutoCloseable {
    val size: Long

    /** Reads exactly [length] bytes at [position] into [buffer]. */
    fun readFully(position: Long, buffer: ByteArray, offset: Int, length: Int)

    override fun close() {}
}

class FileByteSource(file: File) : ByteSource {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()

    @Synchronized
    override fun readFully(position: Long, buffer: ByteArray, offset: Int, length: Int) {
        raf.seek(position)
        raf.readFully(buffer, offset, length)
    }

    override fun close() = raf.close()
}

class BytesSource(private val bytes: ByteArray) : ByteSource {
    override val size: Long = bytes.size.toLong()
    override fun readFully(position: Long, buffer: ByteArray, offset: Int, length: Int) {
        if (position < 0 || position + length > bytes.size) throw EOFException()
        System.arraycopy(bytes, position.toInt(), buffer, offset, length)
    }
}

/**
 * The start of a vault file — header and meta block — enough for lists:
 * name, size, date and the small picture, without the content.
 */
class VaultHead(val header: VaultFormat.Header, val meta: VaultMeta, val thumbnail: ByteArray?) {
    companion object {
        /** How many bytes to ask for first: the header and a typical meta block. */
        const val FIRST_READ = VaultFormat.HEADER_SIZE + 96 * 1024

        /** Bytes needed for the head of a file whose first [HEADER_SIZE][VaultFormat.HEADER_SIZE] bytes are [start]. */
        fun lengthNeeded(start: ByteArray): Int = VaultFormat.HEADER_SIZE + VaultFormat.Header.parse(start).metaLength

        /** Throws [VaultFormatException] or [javax.crypto.AEADBadTagException] for anything not ours or damaged. */
        fun parse(bytes: ByteArray, master: MasterKey): VaultHead {
            val header = VaultFormat.Header.parse(bytes)
            val end = VaultFormat.HEADER_SIZE + header.metaLength
            if (bytes.size < end) throw VaultFormatException("head cut short")
            val keys = VaultFormat.FileKeys(master, header.salt)
            val plain = Primitives.open(
                keys.meta,
                ByteArray(Primitives.NONCE_BYTES),
                bytes.copyOfRange(VaultFormat.HEADER_SIZE, end),
                header.raw,
            )
            val buffer = ByteBuffer.wrap(plain)
            val textLength = buffer.int
            if (textLength < 0 || textLength > plain.size - 4) throw VaultFormatException("meta")
            val text = String(plain, 4, textLength, Charsets.UTF_8)
            val meta = VaultFormat.json.decodeFromString(VaultMeta.serializer(), text)
            val thumbStart = 4 + textLength
            val thumb = if (header.hasThumb && plain.size > thumbStart) plain.copyOfRange(thumbStart, plain.size) else null
            return VaultHead(header, meta, thumb)
        }
    }
}

/**
 * Reads a vault file back, at any position. Each segment's tag is checked
 * before a byte of it is handed out; a wrong key or a changed byte throws.
 */
class VaultReader(private val source: ByteSource, master: MasterKey) : AutoCloseable {
    val head: VaultHead
    private val keys: VaultFormat.FileKeys
    private val header: VaultFormat.Header

    init {
        val start = ByteArray(VaultFormat.HEADER_SIZE)
        if (source.size < VaultFormat.HEADER_SIZE) throw VaultFormatException("too short")
        source.readFully(0, start, 0, start.size)
        val parsed = VaultFormat.Header.parse(start)
        if (source.size != parsed.cipherSize) throw VaultFormatException("size does not match: cut off or padded")
        val headBytes = ByteArray(VaultFormat.HEADER_SIZE + parsed.metaLength)
        source.readFully(0, headBytes, 0, headBytes.size)
        head = VaultHead.parse(headBytes, master)
        header = head.header
        keys = VaultFormat.FileKeys(master, header.salt)
    }

    val plainSize: Long get() = header.plainSize
    val meta: VaultMeta get() = head.meta
    private val segmentCount = VaultFormat.segmentCount(header.plainSize, header.segment)

    private var cachedIndex = -1L
    private var cached: ByteArray = ByteArray(0)

    @Synchronized
    fun segment(index: Long): ByteArray {
        if (index == cachedIndex) return cached
        require(index in 0 until segmentCount) { "segment $index" }
        val last = index == segmentCount - 1
        val plainLength = if (last) (header.plainSize - index * header.segment).toInt() else header.segment
        val sealed = ByteArray(plainLength + Primitives.TAG_BYTES)
        val position = header.contentStart + index * (header.segment + Primitives.TAG_BYTES)
        source.readFully(position, sealed, 0, sealed.size)
        val plain = Primitives.gcm(Cipher.DECRYPT_MODE, keys.content, VaultFormat.contentNonce(header.prefix, index, last)).doFinal(sealed)
        cachedIndex = index
        cached = plain
        return plain
    }

    /** Plain bytes at [position]; returns how many were read, -1 at the end. */
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= header.plainSize) return -1
        var done = 0
        var at = position
        while (done < length && at < header.plainSize) {
            val index = at / header.segment
            val inSegment = (at - index * header.segment).toInt()
            val plain = segment(index)
            val take = minOf(length - done, plain.size - inSegment)
            System.arraycopy(plain, inSegment, buffer, offset + done, take)
            done += take
            at += take
        }
        return done
    }

    fun inputStream(): InputStream = object : InputStream() {
        private var position = 0L
        private val one = ByteArray(1)
        override fun read(): Int = if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val n = this@VaultReader.read(position, b, off, len)
            if (n > 0) position += n
            return n
        }
        override fun skip(n: Long): Long {
            val skipped = n.coerceIn(0, header.plainSize - position)
            position += skipped
            return skipped
        }
        override fun available(): Int = (header.plainSize - position).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** Decrypts everything into [target], checking every segment. */
    fun decryptTo(target: OutputStream, progress: (Long) -> Unit = {}) {
        var done = 0L
        for (index in 0 until segmentCount) {
            val plain = segment(index)
            target.write(plain)
            done += plain.size
            progress(done)
        }
    }

    override fun close() = source.close()
}
