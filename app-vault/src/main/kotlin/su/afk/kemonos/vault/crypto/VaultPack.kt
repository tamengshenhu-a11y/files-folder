package su.afk.kemonos.vault.crypto

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.Inflater

/** One file in a pack, as its directory tells it: enough for the lists and to find its bytes. */
data class PackMember(val name: String, val size: Long, val modified: Long, val headLength: Int)

/**
 * Many small files in one Drive file ("PVP1"): Drive allows only a few new
 * files a second, so a folder of small files goes up as one file, one write,
 * instead of one write each.
 *
 * Every member stays a whole vault file ([VaultFormat], its own keys and
 * small picture). Its head (header and sealed meta) and its content are laid
 * out apart:
 *
 * ```
 *   0   "PVP1", version 1, 3 reserved        8
 *   8   directory length, 4 reserved          8
 *   16  directory (sealed)
 *   …   head 0 ‖ head 1 ‖ …     every small picture of the pack in one read
 *   …   content 0 ‖ content 1 ‖ …
 * ```
 *
 * so head i ‖ content i is member i exactly as a file of its own.
 *
 * The directory gives each member's name, plain size, date and head length
 * (every position follows from those). It is deflated and sealed with a key
 * from the master key and the pack's own salt —
 * `salt 16 ‖ AES-256-GCM(key, zero nonce, deflate(directory), aad "PVP1")` —
 * and kept twice: in the file, and in the file's private Drive properties
 * ([toProperties]), so a listing of Drive gives every member's name with no
 * file read.
 */
object VaultPack {
    val MAGIC = byteArrayOf('P'.code.toByte(), 'V'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte())
    private const val VERSION: Byte = 1
    const val HEADER_SIZE = 16
    private const val SALT_BYTES = 16

    /** Drive keeps at most 30 private properties a file, each key and value 124 bytes at most. */
    const val PROPERTY_CHARS = 120
    const val DIRECTORY_PROPERTIES = 24
    private const val PROPERTY_PREFIX = "d"

    /** Which members were deleted since (a bit each). */
    const val DELETED_PROPERTY = "px"

    /** The bitmap of deleted members stays inside one property. */
    const val MAX_MEMBERS = 100

    /** A directory this large unpacked is not one of ours. */
    private const val MAX_PLAIN = 1 shl 20

    /** Bytes of a sealed directory that fit in the properties. */
    const val MAX_SEALED = DIRECTORY_PROPERTIES * PROPERTY_CHARS * 3 / 4

    fun header(sealedLength: Int): ByteArray =
        ByteBuffer.allocate(HEADER_SIZE).put(MAGIC).put(VERSION).put(0).put(0).put(0).putInt(sealedLength).putInt(0).array()

    /** The directory's length from a pack's first [HEADER_SIZE] bytes. */
    fun directoryLength(start: ByteArray): Int {
        if (start.size < HEADER_SIZE || !start.copyOfRange(0, 4).contentEquals(MAGIC) || start[4] != VERSION) throw VaultFormatException("not a pack")
        val length = ByteBuffer.wrap(start, 8, 4).int
        if (length !in 1..MAX_PLAIN) throw VaultFormatException("pack directory size")
        return length
    }

    fun seal(master: MasterKey, segment: Int, members: List<PackMember>): ByteArray {
        val plain = encode(segment, members)
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        val packed = try {
            deflater.setInput(plain)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            out.toByteArray()
        } finally {
            deflater.end()
        }
        val salt = Primitives.randomBytes(SALT_BYTES)
        return salt + Primitives.seal(keyOf(master, salt), ByteArray(Primitives.NONCE_BYTES), packed, MAGIC)
    }

    /** The directory of [sealed]; throws for one of another vault or damaged. */
    fun open(master: MasterKey, sealed: ByteArray): PackDirectory {
        if (sealed.size < SALT_BYTES + Primitives.TAG_BYTES) throw VaultFormatException("pack directory")
        val salt = sealed.copyOfRange(0, SALT_BYTES)
        val packed = Primitives.open(keyOf(master, salt), ByteArray(Primitives.NONCE_BYTES), sealed.copyOfRange(SALT_BYTES, sealed.size), MAGIC)
        val inflater = Inflater(true)
        val plain = try {
            inflater.setInput(packed)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_PLAIN) throw VaultFormatException("pack directory too large")
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
        return decode(plain, sealed.size)
    }

    private fun keyOf(master: MasterKey, salt: ByteArray) = master.derive("pawvault pack directory v1", salt)

    private fun encode(segment: Int, members: List<PackMember>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(VERSION.toInt())
        varint(out, segment.toLong())
        varint(out, members.size.toLong())
        var previous = 0L
        for (m in members) {
            val name = m.name.toByteArray(Charsets.UTF_8)
            varint(out, name.size.toLong())
            out.write(name)
            varint(out, m.size)
            val delta = m.modified - previous
            varint(out, (delta shl 1) xor (delta shr 63))
            previous = m.modified
            varint(out, m.headLength.toLong())
        }
        return out.toByteArray()
    }

    private fun decode(plain: ByteArray, sealedLength: Int): PackDirectory {
        val input = Cursor(plain)
        if (input.byte() != VERSION.toInt()) throw VaultFormatException("pack version")
        val segment = input.varint().toInt()
        if (segment !in 1024..(64 * 1024 * 1024)) throw VaultFormatException("pack segment")
        val count = input.varint().toInt()
        if (count !in 1..MAX_MEMBERS) throw VaultFormatException("pack members")
        var previous = 0L
        val members = List(count) {
            val nameLength = input.varint().toInt()
            val name = String(input.bytes(nameLength), Charsets.UTF_8)
            val size = input.varint()
            val zig = input.varint()
            val modified = previous + ((zig ushr 1) xor -(zig and 1))
            previous = modified
            val head = input.varint().toInt()
            if (size < 0 || head !in VaultFormat.HEADER_SIZE + Primitives.TAG_BYTES..VaultFormat.HEADER_SIZE + VaultFormat.MAX_META) {
                throw VaultFormatException("pack member")
            }
            PackMember(name, size, modified, head)
        }
        return PackDirectory(segment, members, sealedLength)
    }

    private fun varint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private class Cursor(private val data: ByteArray) {
        private var at = 0
        fun byte(): Int = if (at < data.size) data[at++].toInt() and 0xFF else throw VaultFormatException("pack directory cut short")
        fun bytes(n: Int): ByteArray {
            if (n < 0 || at + n > data.size) throw VaultFormatException("pack directory cut short")
            return data.copyOfRange(at, at + n).also { at += n }
        }
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (shift < 64) {
                val b = byte()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
            throw VaultFormatException("pack number")
        }
    }

    /** The sealed directory as Drive properties: d0, d1, … of [PROPERTY_CHARS] characters each. */
    fun toProperties(sealed: ByteArray): Map<String, String> {
        val text = Primitives.toB64Url(sealed)
        require(text.length <= DIRECTORY_PROPERTIES * PROPERTY_CHARS) { "directory too large for the properties" }
        return text.chunked(PROPERTY_CHARS).mapIndexed { i, part -> "$PROPERTY_PREFIX$i" to part }.toMap()
    }

    /** The sealed directory back from a file's properties; null when they hold none (whole). */
    fun fromProperties(properties: Map<String, String>): ByteArray? {
        val text = StringBuilder()
        for (i in 0 until DIRECTORY_PROPERTIES) text.append(properties["$PROPERTY_PREFIX$i"] ?: break)
        if (text.isEmpty()) return null
        return Primitives.fromB64Url(text.toString())
    }

    /** Whether a sealed directory of [sealedLength] bytes fits in the properties. */
    fun fits(sealedLength: Int): Boolean = (sealedLength * 4 + 2) / 3 <= DIRECTORY_PROPERTIES * PROPERTY_CHARS

    fun deletedOf(properties: Map<String, String>): Set<Int> {
        val bits = properties[DELETED_PROPERTY]?.let(Primitives::fromB64Url) ?: return emptySet()
        val out = HashSet<Int>()
        bits.forEachIndexed { byte, b -> for (bit in 0 until 8) if ((b.toInt() shr bit) and 1 == 1) out += byte * 8 + bit }
        return out
    }

    fun deletedProperty(deleted: Set<Int>): String {
        val bits = ByteArray(((deleted.maxOrNull() ?: 0) / 8) + 1)
        deleted.forEach { i -> bits[i / 8] = (bits[i / 8].toInt() or (1 shl (i % 8))).toByte() }
        return Primitives.toB64Url(bits)
    }

    /** A member's id in the vault: the pack's Drive id and its place in it. */
    fun memberId(packId: String, index: Int): String = "$packId$ID_SEPARATOR$index"

    /** (pack id, index) of a member id; null for a file of its own. */
    fun splitId(id: String): Pair<String, Int>? {
        val at = id.lastIndexOf(ID_SEPARATOR)
        if (at <= 0) return null
        val index = id.substring(at + 1).toIntOrNull() ?: return null
        return id.substring(0, at) to index
    }

    private const val ID_SEPARATOR = '~'
}

/** Where everything of a pack is, from its directory. */
class PackDirectory(val segment: Int, val members: List<PackMember>, sealedLength: Int) {
    val headsStart: Long = (VaultPack.HEADER_SIZE + sealedLength).toLong()
    private val headStarts = LongArray(members.size)
    private val contentStarts = LongArray(members.size)
    val contentsStart: Long
    val length: Long

    init {
        var at = headsStart
        members.forEachIndexed { i, m ->
            headStarts[i] = at
            at += m.headLength
        }
        contentsStart = at
        members.forEachIndexed { i, m ->
            contentStarts[i] = at
            at += contentLength(i)
        }
        length = at
    }

    val size: Int get() = members.size

    fun headStart(i: Int): Long = headStarts[i]

    fun contentStart(i: Int): Long = contentStarts[i]

    fun contentLength(i: Int): Long {
        val m = members[i]
        return m.size + Primitives.TAG_BYTES * VaultFormat.segmentCount(m.size, segment)
    }

    /** Bytes of member [i] as a vault file of its own. */
    fun memberLength(i: Int): Long = members[i].headLength + contentLength(i)
}

/**
 * A pack to upload: the files with their plans ([SealedPlan]), and the bytes
 * of the pack made as they are sent, like a single file's.
 */
class PackPlan private constructor(
    val directory: PackDirectory,
    val sealedDirectory: ByteArray,
    private val parts: List<Pair<SealedPlan, File>>,
) {
    val length: Long get() = directory.length
    val plans: List<SealedPlan> get() = parts.map { it.first }
    val heads: List<ByteArray> get() = parts.map { it.first.head }
    val files: List<File> get() = parts.map { it.second }
    private val start: ByteArray = VaultPack.header(sealedDirectory.size) + sealedDirectory

    /** Encrypted bytes [from] until [until] (exclusive) of the pack; [sent] gets each part's length. */
    fun writeRange(from: Long, until: Long, output: OutputStream, sent: (Int) -> Unit = {}) {
        require(from in 0..until && until <= length) { "range $from..$until of $length" }
        var at = from
        fun bytes(offset: Long, data: ByteArray) {
            val end = offset + data.size
            if (at >= end || until <= offset || at >= until) return
            val a = (at - offset).toInt()
            val b = (minOf(until, end) - offset).toInt()
            output.write(data, a, b - a)
            sent(b - a)
            at += b - a
        }
        bytes(0, start)
        parts.forEachIndexed { i, (plan, _) -> bytes(directory.headStart(i), plan.head) }
        parts.forEachIndexed { i, (plan, file) ->
            if (at >= until) return
            val offset = directory.contentStart(i)
            val end = offset + directory.contentLength(i)
            if (at >= end || until <= offset) return@forEachIndexed
            val a = plan.head.size + (at - offset)
            val b = plan.head.size + (minOf(until, end) - offset)
            RandomAccessFile(file, "r").use { raf -> plan.writeRange(raf, a, b, output, sent) }
            at += b - a
        }
        if (at != until) throw IOException("pack range not written whole")
    }

    companion object {
        /**
         * A pack of the first of [candidates] that fit: at most [maxMembers]
         * and [maxBytes], and a directory the Drive properties can hold. At
         * least the first is taken.
         */
        fun build(master: MasterKey, candidates: List<Pair<SealedPlan, File>>, maxMembers: Int = VaultPack.MAX_MEMBERS, maxBytes: Long = Long.MAX_VALUE): PackPlan {
            require(candidates.isNotEmpty())
            val segment = candidates.first().first.segment
            fun memberOf(plan: SealedPlan) = PackMember(plan.meta.name, plan.plainSize, plan.meta.modified, plan.head.size)
            var taken = 1
            var bytes = candidates.first().first.cipherSize
            var sealed = VaultPack.seal(master, segment, listOf(memberOf(candidates.first().first)))
            while (taken < candidates.size && taken < minOf(maxMembers, VaultPack.MAX_MEMBERS)) {
                val next = candidates[taken].first
                if (next.segment != segment || bytes + next.cipherSize > maxBytes) break
                val trial = VaultPack.seal(master, segment, candidates.take(taken + 1).map { memberOf(it.first) })
                if (!VaultPack.fits(trial.size)) break
                sealed = trial
                bytes += next.cipherSize
                taken++
            }
            val parts = candidates.take(taken)
            return PackPlan(VaultPack.open(master, sealed), sealed, parts)
        }
    }
}
