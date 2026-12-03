package su.afk.kemonos.browseextract.layers

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Reads at any position of a file, from several threads at once. */
class FileBytes(file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    private val channel = raf.channel
    val size: Long = channel.size()

    fun read(position: Long, into: ByteArray, offset: Int = 0, length: Int = into.size - offset) {
        if (length <= 0) return
        val buffer = ByteBuffer.wrap(into, offset, length)
        var at = position
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n < 0) throw EOFException("end of file at $at")
            at += n
        }
    }

    fun cursor(position: Long = 0L) = Cursor(this, position)

    override fun close() = raf.close()
}

/** Reads big-endian numbers one after another, through a buffer. */
class Cursor(private val bytes: FileBytes, start: Long) {
    private val buffer = ByteArray(BUFFER)
    private var bufferStart = 0L
    private var bufferLength = 0
    var position: Long = start
        private set

    fun seek(to: Long) {
        position = to
    }

    fun skip(n: Long) {
        position += n
    }

    private fun ensure(n: Int) {
        if (position >= bufferStart && position + n <= bufferStart + bufferLength) return
        bufferStart = position
        val left = bytes.size - position
        if (left < n) throw EOFException("wanted $n bytes at $position, file has $left")
        bufferLength = minOf(BUFFER.toLong(), left).toInt()
        bytes.read(bufferStart, buffer, 0, bufferLength)
    }

    fun u8(): Int {
        ensure(1)
        val v = buffer[(position - bufferStart).toInt()].toInt() and 0xFF
        position++
        return v
    }

    fun u16(): Int = (u8() shl 8) or u8()

    fun s16(): Int = u16().toShort().toInt()

    fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()

    fun s32(): Int = u32().toInt()

    fun u64(): Long = (u32() shl 32) or u32()

    fun bytes(n: Int): ByteArray {
        val out = ByteArray(n)
        if (n == 0) return out
        if (n > BUFFER) {
            bytes.read(position, out)
            position += n
            return out
        }
        ensure(n)
        System.arraycopy(buffer, (position - bufferStart).toInt(), out, 0, n)
        position += n
        return out
    }

    fun ascii(n: Int): String = String(bytes(n), Charsets.ISO_8859_1)

    /** The next [n] bytes as text, without moving. null at the end of the file. */
    fun peekAscii(n: Int): String? {
        if (position + n > bytes.size) return null
        val here = position
        return ascii(n).also { position = here }
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}
