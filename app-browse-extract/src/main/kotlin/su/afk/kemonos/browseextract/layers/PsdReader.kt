package su.afk.kemonos.browseextract.layers

import java.io.File
import java.io.IOException
import java.util.zip.Inflater

/**
 * Photoshop files (.psd, and .psb for big ones), read the way Adobe's file
 * format specification describes them.
 *
 * Only the layer records are read here; each layer's pixels are read from
 * the file when a band of its rows is wanted ([PsdChannel]). RLE (what
 * Photoshop and CLIP STUDIO write) and raw rows are read at any row; ZIP
 * channels are inflated from the top.
 *
 * 8 and 16 bits per channel, RGB and grayscale. Anything else (32 bits,
 * bitmap, indexed, CMYK, Lab) shows the merged picture, without layers.
 */
object PsdReader {

    class Header(val psb: Boolean, val channels: Int, val width: Int, val height: Int, val depth: Int, val mode: Int)

    fun isPsd(file: File): Boolean = runCatching {
        file.inputStream().use { input -> String(ByteArray(4).also { input.read(it) }, Charsets.ISO_8859_1) == "8BPS" }
    }.getOrDefault(false)

    fun read(file: File): LayerDoc {
        val bytes = FileBytes(file)
        try {
            return read(bytes)
        } catch (error: Throwable) {
            bytes.close()
            throw error
        }
    }

    private fun read(bytes: FileBytes): LayerDoc {
        val c = bytes.cursor()
        if (c.ascii(4) != "8BPS") throw IOException("PSD ではありません")
        val version = c.u16()
        if (version != 1 && version != 2) throw IOException("PSD の版 $version は読めません")
        val psb = version == 2
        c.skip(6)
        val channelCount = c.u16()
        /** Rows first, then columns. */
        val rows = c.u32().toInt()
        val columns = c.u32().toInt()
        val header = Header(psb, channelCount, width = columns, height = rows, depth = c.u16(), mode = c.u16())
        c.skip(c.u32()) // colour mode data
        c.skip(c.u32()) // image resources

        val layerAndMaskLength = if (psb) c.u64() else c.u32()
        val layerAndMaskStart = c.position
        val mergedAt = layerAndMaskStart + layerAndMaskLength

        val supported = (header.mode == MODE_RGB || header.mode == MODE_GRAY) && (header.depth == 8 || header.depth == 16)
        var records: List<Record> = emptyList()
        var transparentMerged = false
        if (layerAndMaskLength > 0 && supported) {
            val infoLength = if (psb) c.u64() else c.u32()
            val infoStart = c.position
            if (infoLength > 0) {
                val count = c.s16()
                transparentMerged = count < 0
                records = readLayers(c, header, kotlin.math.abs(count))
            }
            c.seek(infoStart + infoLength)
            /** 16-bit files keep their layers in a global "Lr16" block instead. */
            if (records.isEmpty() && c.position + 4 <= mergedAt) {
                c.skip(c.u32()) // global layer mask info
                records = readGlobalBlocks(c, header, mergedAt)
            }
        }

        val merged = runCatching { mergedPixels(bytes, header, mergedAt, transparentMerged) }.getOrNull()
        val limitation = when {
            header.mode != MODE_RGB && header.mode != MODE_GRAY -> "このカラーモードのレイヤーは表示できません(統合画像のみ)"
            header.depth != 8 && header.depth != 16 -> "${header.depth} ビットのレイヤーは表示できません(統合画像のみ)"
            records.isEmpty() -> "レイヤーがありません"
            else -> null
        }
        var nextId = 1
        val layers = buildTree(records, bytes, header) { nextId++ }
        return LayerDoc(
            width = header.width,
            height = header.height,
            layers = layers,
            format = LayerDoc.Format.PSD,
            merged = merged,
            limitation = limitation,
            resources = bytes,
        )
    }

    // ---- layer records ----------------------------------------------------------------------

    private class ChannelInfo(val id: Int, val length: Long)

    private class Record(
        val top: Int, val left: Int, val bottom: Int, val right: Int,
        val channels: List<ChannelInfo>,
        val blendKey: String,
        val opacity: Int,
        val clipping: Boolean,
        val hidden: Boolean,
        val mask: MaskRect?,
        val name: String,
        val divider: Int,
        val dividerBlend: String?,
        val fillOpacity: Int,
        val otherKind: String?,
    ) {
        /** Filled in once the channel data offsets are known. */
        var data: List<PsdChannel> = emptyList()
    }

    private class MaskRect(val top: Int, val left: Int, val bottom: Int, val right: Int, val defaultColor: Int, val disabled: Boolean)

    private fun readLayers(c: Cursor, header: Header, count: Int): List<Record> {
        val records = (0 until count).map { readRecord(c, header) }
        /** Channel image data follows the records, layer by layer, channel by channel. */
        records.forEach { record ->
            record.data = record.channels.map { channel ->
                val start = c.position
                val compression = c.u16()
                val (w, h) = when (channel.id) {
                    USER_MASK -> record.mask?.let { (it.right - it.left) to (it.bottom - it.top) } ?: (0 to 0)
                    REAL_MASK -> 0 to 0
                    else -> (record.right - record.left) to (record.bottom - record.top)
                }
                PsdChannel(
                    id = channel.id,
                    compression = compression,
                    offset = start + 2,
                    length = channel.length - 2,
                    width = maxOf(0, w),
                    height = maxOf(0, h),
                    depth = header.depth,
                    psb = header.psb,
                ).also { c.seek(start + channel.length) }
            }
        }
        return records
    }

    private fun readRecord(c: Cursor, header: Header): Record {
        val top = c.s32()
        val left = c.s32()
        val bottom = c.s32()
        val right = c.s32()
        val channelCount = c.u16()
        val channels = (0 until channelCount).map { ChannelInfo(c.s16(), if (header.psb) c.u64() else c.u32()) }
        c.skip(4) // "8BIM"
        val blendKey = c.ascii(4)
        val opacity = c.u8()
        val clipping = c.u8() != 0
        val flags = c.u8()
        c.skip(1)
        val extraLength = c.u32()
        val extraStart = c.position
        val extraEnd = extraStart + extraLength

        val maskLength = c.u32()
        val maskStart = c.position
        var mask: MaskRect? = null
        if (maskLength >= 18) {
            val mt = c.s32()
            val ml = c.s32()
            val mb = c.s32()
            val mr = c.s32()
            val defaultColor = c.u8()
            val maskFlags = c.u8()
            mask = MaskRect(mt, ml, mb, mr, defaultColor, disabled = maskFlags and 2 != 0)
        }
        c.seek(maskStart + maskLength)
        c.skip(c.u32()) // blending ranges
        val nameLength = c.u8()
        var name = String(c.bytes(nameLength), WINDOWS_1252)
        val nameTotal = 1 + nameLength
        c.skip(((nameTotal + 3) / 4 * 4 - nameTotal).toLong())

        var divider = 0
        var dividerBlend: String? = null
        var fillOpacity = 255
        var otherKind: String? = null
        while (c.position + 12 <= extraEnd) {
            if (!resync(c, extraEnd)) break
            c.skip(4)
            val key = c.ascii(4)
            val length = if (header.psb && key in LONG_KEYS) c.u64() else c.u32()
            val dataStart = c.position
            when (key) {
                "luni" -> {
                    val chars = c.u32().toInt()
                    if (chars in 0..4096) name = String(c.bytes(chars * 2), Charsets.UTF_16BE).trimEnd('\u0000')
                }
                "lsct", "lsdk" -> {
                    divider = c.u32().toInt()
                    if (length >= 12) {
                        c.skip(4)
                        dividerBlend = c.ascii(4)
                    }
                }
                "iOpa" -> fillOpacity = c.u8()
                in ADJUSTMENTS -> otherKind = otherKind ?: "調整レイヤー"
                in FILLS -> otherKind = otherKind ?: "塗りつぶしレイヤー"
            }
            c.seek(dataStart + length)
        }
        c.seek(extraEnd)
        return Record(
            top, left, bottom, right, channels, blendKey, opacity, clipping,
            hidden = flags and 2 != 0,
            mask = mask,
            name = name,
            divider = divider,
            dividerBlend = dividerBlend,
            fillOpacity = fillOpacity,
            otherKind = otherKind,
        )
    }

    /** Writers pad blocks differently: find the next "8BIM"/"8B64" within three bytes. */
    private fun resync(c: Cursor, end: Long): Boolean {
        repeat(4) {
            if (c.position + 4 > end) return false
            val sig = c.peekAscii(4) ?: return false
            if (sig == "8BIM" || sig == "8B64") return true
            c.skip(1)
        }
        return false
    }

    private fun readGlobalBlocks(c: Cursor, header: Header, end: Long): List<Record> {
        while (c.position + 12 <= end) {
            if (!resync(c, end)) return emptyList()
            c.skip(4)
            val key = c.ascii(4)
            val length = if (header.psb && key in LONG_KEYS) c.u64() else c.u32()
            val dataStart = c.position
            if ((key == "Lr16" && header.depth == 16) || key == "Layr") {
                val count = kotlin.math.abs(c.s16())
                return readLayers(c, header, count)
            }
            c.seek(dataStart + length)
        }
        return emptyList()
    }

    // ---- tree ----------------------------------------------------------------------------------

    private fun buildTree(records: List<Record>, bytes: FileBytes, header: Header, nextId: () -> Int): List<LayerNode> {
        val stack = ArrayDeque<MutableList<LayerNode>>()
        stack.addLast(mutableListOf())
        records.forEach { record ->
            when (record.divider) {
                DIVIDER_BOUNDING -> stack.addLast(mutableListOf())
                DIVIDER_OPEN, DIVIDER_CLOSED -> {
                    val children = if (stack.size > 1) stack.removeLast() else mutableListOf()
                    stack.last() += LayerNode.Group(
                        id = nextId(),
                        name = record.name,
                        visible = !record.hidden,
                        opacity = record.opacity,
                        blend = Blend.fromPsd(record.dividerBlend ?: record.blendKey),
                        clipped = record.clipping,
                        children = children,
                        mask = maskOf(record, bytes),
                    )
                }
                else -> stack.last() += pixelNode(record, bytes, header, nextId())
            }
        }
        /** An unclosed group: keep its layers rather than drop them. */
        while (stack.size > 1) {
            val orphans = stack.removeLast()
            stack.last().addAll(orphans)
        }
        return stack.last()
    }

    private fun pixelNode(record: Record, bytes: FileBytes, header: Header, id: Int): LayerNode {
        val bounds = Box(record.left, record.top, record.right, record.bottom)
        val colour = record.data.filter { it.id >= 0 || it.id == TRANSPARENCY }
        if (record.otherKind != null && (bounds.isEmpty || colour.none { it.id >= 0 })) {
            return LayerNode.Other(id, record.name, !record.hidden, record.opacity, Blend.fromPsd(record.blendKey), record.clipping, record.otherKind)
        }
        val pixels = if (bounds.isEmpty) null else PsdLayerPixels(bytes, bounds, record.data, header.mode)
        return LayerNode.Pixels(
            id = id,
            name = record.name,
            visible = !record.hidden,
            opacity = record.opacity,
            blend = Blend.fromPsd(record.blendKey),
            clipped = record.clipping,
            fillOpacity = record.fillOpacity,
            pixels = pixels,
            mask = maskOf(record, bytes),
        )
    }

    private fun maskOf(record: Record, bytes: FileBytes): MaskPixels? {
        val rect = record.mask ?: return null
        if (rect.disabled) return null
        val channel = record.data.firstOrNull { it.id == USER_MASK } ?: return null
        val box = Box(rect.left, rect.top, rect.right, rect.bottom)
        return PsdMaskPixels(bytes, box, rect.defaultColor, channel)
    }

    // ---- merged picture ------------------------------------------------------------------------

    private fun mergedPixels(bytes: FileBytes, header: Header, at: Long, transparent: Boolean): LayerPixels? {
        if (header.depth != 8 && header.depth != 16) return null
        val c = bytes.cursor(at)
        val compression = c.u16()
        val start = c.position
        val count = header.channels
        val rowBytes = header.width.toLong() * header.depth / 8
        val channels = when (compression) {
            RAW -> (0 until count).map { i ->
                PsdChannel(i, RAW, start + i * rowBytes * header.height, rowBytes * header.height, header.width, header.height, header.depth, header.psb)
            }
            RLE -> {
                /** All channels' row counts come first, then all channels' rows. */
                val countSize = if (header.psb) 4 else 2
                val counts = LongArray(count * header.height)
                c.seek(start)
                for (i in counts.indices) counts[i] = if (header.psb) c.u32() else c.u16().toLong()
                var dataAt = start + counts.size.toLong() * countSize
                (0 until count).map { ch ->
                    val offsets = LongArray(header.height + 1)
                    offsets[0] = dataAt
                    for (y in 0 until header.height) offsets[y + 1] = offsets[y] + counts[ch * header.height + y]
                    dataAt = offsets[header.height]
                    PsdChannel(ch, RLE, start, 0, header.width, header.height, header.depth, header.psb, rowOffsets = offsets)
                }
            }
            else -> return null
        }
        val ids = when (header.mode) {
            MODE_GRAY -> listOf(0) + (if (transparent && count >= 2) listOf(TRANSPARENCY) else emptyList())
            else -> listOf(0, 1, 2) + (if (transparent && count >= 4) listOf(TRANSPARENCY) else emptyList())
        }
        val relabelled = channels.take(ids.size).mapIndexed { i, ch -> ch.withId(ids[i]) }
        val mode = if (header.mode == MODE_GRAY) MODE_GRAY else MODE_RGB
        if (header.mode != MODE_RGB && header.mode != MODE_GRAY) return null
        return PsdLayerPixels(bytes, Box(0, 0, header.width, header.height), relabelled, mode)
    }

    const val MODE_GRAY = 1
    const val MODE_RGB = 3
    const val RAW = 0
    const val RLE = 1
    const val ZIP = 2
    const val ZIP_PREDICTED = 3
    const val TRANSPARENCY = -1
    const val USER_MASK = -2
    const val REAL_MASK = -3
    private const val DIVIDER_OPEN = 1
    private const val DIVIDER_CLOSED = 2
    private const val DIVIDER_BOUNDING = 3
    private val WINDOWS_1252 = runCatching { charset("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
    private val LONG_KEYS = setOf("LMsk", "Lr16", "Lr32", "Layr", "Mt16", "Mt32", "Mtrn", "Alph", "FMsk", "lnk2", "FEid", "FXid", "PxSD")
    private val ADJUSTMENTS = setOf(
        "levl", "curv", "brit", "blnc", "blwh", "hue ", "hue2", "selc", "mixr", "grdm", "phfl", "expA", "vibA", "thrs", "post", "nvrt", "CgEd", "clrL",
    )
    private val FILLS = setOf("SoCo", "GdFl", "PtFl")
}

/** One channel of one layer: where its rows are in the file and how they are packed. */
class PsdChannel(
    val id: Int,
    val compression: Int,
    val offset: Long,
    val length: Long,
    val width: Int,
    val height: Int,
    val depth: Int,
    val psb: Boolean,
    /** For RLE: where each row starts, plus where the last one ends. Read from the file when null. */
    private var rowOffsets: LongArray? = null,
) {
    fun withId(newId: Int) = PsdChannel(newId, compression, offset, length, width, height, depth, psb, rowOffsets)

    private val rowBytes = width * depth / 8

    @Synchronized
    private fun offsets(bytes: FileBytes): LongArray {
        rowOffsets?.let { return it }
        val countSize = if (psb) 4 else 2
        val table = ByteArray(height * countSize)
        bytes.read(offset, table)
        val out = LongArray(height + 1)
        out[0] = offset + table.size
        for (y in 0 until height) {
            val n = if (psb) {
                ((table[y * 4].toLong() and 0xFF) shl 24) or ((table[y * 4 + 1].toLong() and 0xFF) shl 16) or
                    ((table[y * 4 + 2].toLong() and 0xFF) shl 8) or (table[y * 4 + 3].toLong() and 0xFF)
            } else {
                ((table[y * 2].toLong() and 0xFF) shl 8) or (table[y * 2 + 1].toLong() and 0xFF)
            }
            out[y + 1] = out[y] + n
        }
        rowOffsets = out
        return out
    }

    /** ZIP channels are inflated from the top: kept going while rows are read in order. */
    private var inflater: Inflater? = null
    private var inflatedRow = 0
    private var inflateAt = 0L
    private var previous: ByteArray? = null

    /** Rows [y0, y1) of this channel as 8-bit samples into [out] (width bytes per row). */
    @Synchronized
    fun rows(bytes: FileBytes, y0: Int, y1: Int, out: ByteArray, outOffset: Int = 0) {
        if (width == 0 || y1 <= y0) return
        val raw = ByteArray(rowBytes)
        when (compression) {
            PsdReader.RAW -> for (y in y0 until y1) {
                bytes.read(offset + y.toLong() * rowBytes, raw)
                toEightBit(raw, out, outOffset + (y - y0) * width)
            }
            PsdReader.RLE -> {
                val offs = offsets(bytes)
                val packed = ByteArray(maxOf(1, (offs[y1] - offs[y0]).toInt()))
                bytes.read(offs[y0], packed, 0, (offs[y1] - offs[y0]).toInt())
                for (y in y0 until y1) {
                    val from = (offs[y] - offs[y0]).toInt()
                    val to = (offs[y + 1] - offs[y0]).toInt()
                    unpackBits(packed, from, to, raw)
                    toEightBit(raw, out, outOffset + (y - y0) * width)
                }
            }
            PsdReader.ZIP, PsdReader.ZIP_PREDICTED -> {
                if (inflater == null || y0 < inflatedRow) restartInflate()
                while (inflatedRow < y1) {
                    inflateRow(bytes, raw)
                    if (compression == PsdReader.ZIP_PREDICTED) unpredict(raw)
                    if (inflatedRow >= y0) toEightBit(raw, out, outOffset + (inflatedRow - y0) * width)
                    inflatedRow++
                }
                if (inflatedRow >= height) {
                    inflater?.end()
                    inflater = null
                }
            }
            else -> Unit
        }
    }

    private fun restartInflate() {
        inflater?.end()
        inflater = Inflater()
        inflatedRow = 0
        inflateAt = offset
        previous = null
    }

    private fun inflateRow(bytes: FileBytes, row: ByteArray) {
        val inf = inflater ?: return
        var filled = 0
        val input = ByteArray(16 * 1024)
        while (filled < row.size) {
            if (inf.needsInput()) {
                val left = (offset + length - inflateAt).coerceAtLeast(0)
                if (left == 0L) break
                val n = minOf(input.size.toLong(), left).toInt()
                bytes.read(inflateAt, input, 0, n)
                inflateAt += n
                inf.setInput(input, 0, n)
            }
            val got = inf.inflate(row, filled, row.size - filled)
            if (got == 0 && (inf.finished() || inf.needsDictionary())) break
            filled += got
        }
    }

    /** "ZIP with prediction": each sample is stored as the difference to the one before it in the row. */
    private fun unpredict(row: ByteArray) {
        if (depth == 16) {
            var prev = 0
            for (i in 0 until row.size / 2) {
                val v = (prev + (((row[i * 2].toInt() and 0xFF) shl 8) or (row[i * 2 + 1].toInt() and 0xFF))) and 0xFFFF
                row[i * 2] = (v shr 8).toByte()
                row[i * 2 + 1] = v.toByte()
                prev = v
            }
        } else {
            for (i in 1 until row.size) row[i] = (row[i] + row[i - 1]).toByte()
        }
    }

    private fun toEightBit(raw: ByteArray, out: ByteArray, at: Int) {
        if (depth == 16) {
            for (x in 0 until width) out[at + x] = raw[x * 2]
        } else {
            System.arraycopy(raw, 0, out, at, width)
        }
    }

    companion object {
        /** PackBits, as Photoshop writes it. Stops at the end of either buffer. */
        fun unpackBits(src: ByteArray, from: Int, to: Int, dst: ByteArray) {
            var i = from
            var o = 0
            while (i < to && o < dst.size) {
                val n = src[i++].toInt()
                when {
                    n >= 0 -> {
                        val count = minOf(n + 1, dst.size - o, to - i)
                        System.arraycopy(src, i, dst, o, count)
                        i += n + 1
                        o += count
                    }
                    n != -128 -> {
                        if (i >= to) break
                        val value = src[i++]
                        val count = minOf(1 - n, dst.size - o)
                        java.util.Arrays.fill(dst, o, o + count, value)
                        o += count
                    }
                }
            }
            if (o < dst.size) java.util.Arrays.fill(dst, o, dst.size, 0)
        }
    }
}

/** A PSD layer's colour and transparency channels put together. */
class PsdLayerPixels(
    private val bytes: FileBytes,
    override val bounds: Box,
    channels: List<PsdChannel>,
    private val mode: Int,
) : LayerPixels {
    private val red = channels.firstOrNull { it.id == 0 }
    private val green = channels.firstOrNull { it.id == 1 }
    private val blue = channels.firstOrNull { it.id == 2 }
    private val alpha = channels.firstOrNull { it.id == PsdReader.TRANSPARENCY }

    override fun readRows(y0: Int, y1: Int, out: IntArray) {
        val w = bounds.width
        val n = (y1 - y0) * w
        if (n <= 0) return
        val ry0 = y0 - bounds.top
        val ry1 = y1 - bounds.top
        fun plane(channel: PsdChannel?): ByteArray? = channel?.let { ByteArray(n).also { buf -> it.rows(bytes, ry0, ry1, buf) } }
        val a = plane(alpha)
        val r = plane(red)
        val g = if (mode == PsdReader.MODE_GRAY) r else plane(green)
        val b = if (mode == PsdReader.MODE_GRAY) r else plane(blue)
        for (i in 0 until n) {
            val av = a?.let { it[i].toInt() and 0xFF } ?: 255
            if (av == 0) {
                out[i] = 0
                continue
            }
            val rv = r?.let { it[i].toInt() and 0xFF } ?: 0
            val gv = g?.let { it[i].toInt() and 0xFF } ?: 0
            val bv = b?.let { it[i].toInt() and 0xFF } ?: 0
            out[i] = if (av == 255) {
                (255 shl 24) or (rv shl 16) or (gv shl 8) or bv
            } else {
                (av shl 24) or ((rv * av + 127) / 255 shl 16) or ((gv * av + 127) / 255 shl 8) or ((bv * av + 127) / 255)
            }
        }
    }
}

class PsdMaskPixels(
    private val bytes: FileBytes,
    override val bounds: Box,
    override val outside: Int,
    private val channel: PsdChannel,
) : MaskPixels {
    override fun readRows(y0: Int, y1: Int, out: ByteArray) {
        if (bounds.isEmpty) return
        channel.rows(bytes, y0 - bounds.top, y1 - bounds.top, out)
    }
}
