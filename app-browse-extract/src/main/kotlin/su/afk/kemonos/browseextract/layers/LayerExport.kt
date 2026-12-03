package su.afk.kemonos.browseextract.layers

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * The picture with the chosen layers, at full size, as PNG.
 *
 * Painted a band of rows at a time and written as it goes: a 5000×7000
 * picture would need 140 MB as one bitmap, a band of 256 rows needs 5 MB.
 */
object LayerExport {

    const val BAND = 256

    /** @return false when [cancelled] stopped it. */
    fun writePng(
        doc: LayerDoc,
        visibility: Visibility,
        out: OutputStream,
        progress: (Float) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Boolean {
        val png = PngWriter(out, doc.width, doc.height)
        var y = 0
        while (y < doc.height) {
            if (cancelled()) return false
            val bottom = minOf(doc.height, y + BAND)
            val band = Box(0, y, doc.width, bottom)
            val surface = Surface(band)
            Compositor(BandPixels(doc, band), visibility).paint(doc.layers, surface)
            png.writeRows(surface.pixels, bottom - y)
            y = bottom
            progress(y.toFloat() / doc.height)
        }
        png.finish()
        return true
    }
}

/** A PNG written row by row: RGBA, 8 bits, the "up" filter. */
class PngWriter(private val out: OutputStream, private val width: Int, private val height: Int) {
    private val chunks = IdatStream()
    private val deflate = DeflaterOutputStream(chunks, Deflater(6), 64 * 1024)
    private var previous = ByteArray(width * 4)
    private var current = ByteArray(width * 4)
    private var rowsWritten = 0

    init {
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteArrayOutputStream()
        DataOutputStream(ihdr).apply {
            writeInt(width)
            writeInt(height)
            writeByte(8)
            writeByte(6)
            writeByte(0)
            writeByte(0)
            writeByte(0)
        }
        chunk("IHDR", ihdr.toByteArray())
    }

    /** [rows] rows of premultiplied ARGB, [width] pixels each. */
    fun writeRows(argb: IntArray, rows: Int) {
        for (r in 0 until rows) {
            val base = r * width
            for (x in 0 until width) {
                val p = argb[base + x]
                val a = p ushr 24
                val o = x * 4
                if (a == 0) {
                    current[o] = 0; current[o + 1] = 0; current[o + 2] = 0; current[o + 3] = 0
                } else {
                    current[o] = unpremultiply((p shr 16) and 0xFF, a)
                    current[o + 1] = unpremultiply((p shr 8) and 0xFF, a)
                    current[o + 2] = unpremultiply(p and 0xFF, a)
                    current[o + 3] = a.toByte()
                }
            }
            deflate.write(2) // "up": the difference to the row above
            val filtered = ByteArray(current.size)
            for (i in current.indices) filtered[i] = (current[i] - previous[i]).toByte()
            deflate.write(filtered)
            val t = previous
            previous = current
            current = t
            rowsWritten++
        }
    }

    fun finish() {
        deflate.finish()
        chunks.flushChunk()
        chunk("IEND", ByteArray(0))
        out.flush()
    }

    private fun unpremultiply(c: Int, a: Int): Byte = if (a >= 255) c.toByte() else minOf(255, (c * 255 + a / 2) / a).toByte()

    private fun chunk(type: String, data: ByteArray, length: Int = data.size) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        DataOutputStream(out).writeInt(length)
        out.write(typeBytes)
        out.write(data, 0, length)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data, 0, length)
        DataOutputStream(out).writeInt(crc.value.toInt())
    }

    private inner class IdatStream : OutputStream() {
        private val buffer = ByteArray(256 * 1024)
        private var filled = 0

        override fun write(b: Int) {
            if (filled == buffer.size) flushChunk()
            buffer[filled++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                if (filled == buffer.size) flushChunk()
                val n = minOf(left, buffer.size - filled)
                System.arraycopy(b, o, buffer, filled, n)
                filled += n
                o += n
                left -= n
            }
        }

        fun flushChunk() {
            if (filled == 0) return
            chunk("IDAT", buffer, filled)
            filled = 0
        }
    }
}
