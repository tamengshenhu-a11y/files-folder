package su.afk.kemonos.vault.crypto

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One file's encryption, fixed before any of it is written: the header and
 * sealed meta block ([head]), and from the header's salt and nonce prefix
 * the keys and nonces of every segment.
 *
 * The same plan and the same plain bytes always give the same encrypted
 * bytes, so any part of the encrypted file can be made again on its own:
 * an upload sends the file encrypted as it goes, with no encrypted copy on
 * the phone, and one that was cut off goes on from the byte Drive has.
 *
 * A plan is only ever used for the one plain file it was made for (the
 * uploader keeps it with that file and drops it when the file is gone), so a
 * nonce never meets other plain bytes.
 */
class SealedPlan private constructor(master: MasterKey, val head: ByteArray) {

    val header: VaultFormat.Header = VaultFormat.Header.parse(head)
    private val contentKey = SecretKeySpec(VaultFormat.FileKeys(master, header.salt).content, "AES")

    /** The file's name, size and date as sealed in [head]; opening it also proves the head is this vault's. */
    val meta: VaultMeta

    init {
        if (head.size.toLong() != header.contentStart) throw VaultFormatException("head length")
        meta = runCatching { VaultHead.parse(head, master).meta }
            .getOrElse { throw VaultFormatException("head does not open with this key") }
    }

    val plainSize: Long get() = header.plainSize
    val segment: Int get() = header.segment

    /** Bytes of the whole encrypted file. */
    val cipherSize: Long get() = header.cipherSize

    private val count: Long = VaultFormat.segmentCount(plainSize, segment)
    private val unit: Long = segment.toLong() + Primitives.TAG_BYTES

    /** Reused for every segment of one write: only the nonce changes. */
    private class Sealer(private val key: SecretKeySpec, segment: Int) {
        val cipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val plain = ByteArray(segment)
        val sealed = ByteArray(segment + Primitives.TAG_BYTES)

        fun seal(prefix: ByteArray, index: Long, last: Boolean, length: Int): Int {
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(Primitives.TAG_BITS, VaultFormat.contentNonce(prefix, index, last)))
            return cipher.doFinal(plain, 0, length, sealed, 0)
        }
    }

    /** Plain bytes in segment [index]. */
    private fun lengthOf(index: Long): Int = minOf(segment.toLong(), plainSize - index * segment).toInt()

    /**
     * The whole encrypted file, reading [input] (exactly [plainSize] bytes)
     * from its start: an encryption into a file or memory.
     */
    fun writeAll(input: InputStream, output: OutputStream, progress: (Long) -> Unit = {}): Long {
        output.write(head)
        var written = head.size.toLong()
        val sealer = Sealer(contentKey, segment)
        var done = 0L
        for (index in 0 until count) {
            val want = lengthOf(index)
            readFully(input, sealer.plain, want)
            val n = sealer.seal(header.prefix, index, index == count - 1, want)
            output.write(sealer.sealed, 0, n)
            written += n
            done += want
            progress(done)
        }
        if (input.read() != -1) throw IOException("the file grew while it was being encrypted")
        return written
    }

    /**
     * Encrypted bytes [from] (inclusive) until [until] (exclusive), reading
     * only the plain segments they need from [plain]. [sent] gets each part's
     * length as it is written.
     */
    fun writeRange(plain: RandomAccessFile, from: Long, until: Long, output: OutputStream, sent: (Int) -> Unit = {}) {
        require(from in 0..until && until <= cipherSize) { "range $from..$until of $cipherSize" }
        if (plain.length() != plainSize) throw IOException("the file changed since it was planned")
        var pos = from
        if (pos < head.size) {
            val end = minOf(until, head.size.toLong()).toInt()
            output.write(head, pos.toInt(), end - pos.toInt())
            sent(end - pos.toInt())
            pos = end.toLong()
        }
        if (pos >= until) return
        val sealer = Sealer(contentKey, segment)
        var index = (pos - head.size) / unit
        var skip = ((pos - head.size) % unit).toInt()
        while (pos < until && index < count) {
            val want = lengthOf(index)
            plain.seek(index * segment)
            plain.readFully(sealer.plain, 0, want)
            val n = sealer.seal(header.prefix, index, index == count - 1, want)
            val take = minOf((n - skip).toLong(), until - pos).toInt()
            output.write(sealer.sealed, skip, take)
            sent(take)
            pos += take
            skip = 0
            index++
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n < 0) throw EOFException("the file shrank while it was being encrypted")
            read += n
        }
    }

    companion object {
        /** A new plan: fresh salt and nonce prefix, so this file's keys are its own. */
        fun create(
            master: MasterKey,
            meta: VaultMeta,
            thumbnail: ByteArray?,
            plainSize: Long,
            segment: Int = VaultFormat.DEFAULT_SEGMENT,
        ): SealedPlan {
            val salt = Primitives.randomBytes(VaultFormat.SALT_BYTES)
            val prefix = Primitives.randomBytes(VaultFormat.PREFIX_BYTES)
            val keys = VaultFormat.FileKeys(master, salt)
            val metaPlain = VaultFormat.metaPlain(meta, thumbnail)
            val metaLength = metaPlain.size + Primitives.TAG_BYTES
            val header = VaultFormat.Header.build(VaultFormat.flagsFor(thumbnail), segment, plainSize, salt, prefix, metaLength)
            val sealedMeta = Primitives.seal(keys.meta, ByteArray(Primitives.NONCE_BYTES), metaPlain, header)
            return SealedPlan(master, header + sealedMeta)
        }

        /** The plan kept from an earlier start ([head]), to go on with the same bytes. */
        fun of(master: MasterKey, head: ByteArray): SealedPlan = SealedPlan(master, head)
    }
}
