package su.afk.kemonos.vault.layers

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.zip.Inflater

/** The tables of a CLIP file's database, a table at a time. Android's SQLite in the app, a map in tests. */
interface ClipDatabase : Closeable {
    fun tables(): Set<String>

    /** Every row of [table], column name to value (Long, Double, String, ByteArray or null). */
    fun rows(table: String): List<Map<String, Any?>>
}

/**
 * CLIP STUDIO PAINT files (.clip).
 *
 * There is no published description; this follows the layout people have
 * worked out (and that the files show):
 *
 * - the file is a chain of chunks after "CSFCHUNK": "CHNKHead", one
 *   "CHNKExta" per stored bitmap, "CHNKSQLi" (a whole SQLite database) and
 *   "CHNKFoot";
 * - the database lists the layers (table Layer: name, visibility, opacity,
 *   blend, clipping, folder, first child and next sibling) and, through
 *   Mipmap → MipmapInfo → Offscreen, which external chunk holds each layer's
 *   pixels;
 * - an external chunk holds the bitmap as 256×256 tiles, each zlib-packed
 *   between "BlockDataBeginChunk" and "BlockDataEndChunk" markers, missing
 *   where the tile is empty;
 * - a colour tile is one plane of alpha then BGRA pixels;
 * - table CanvasPreview holds a PNG of the whole picture.
 */
object ClipReader {

    fun isClip(file: File): Boolean = runCatching {
        file.inputStream().use { input -> String(ByteArray(8).also { input.read(it) }, Charsets.ISO_8859_1) == "CSFCHUNK" }
    }.getOrDefault(false)

    class Chunks(val sqlite: LongRange?, val external: Map<String, LongRange>)

    fun scanChunks(bytes: FileBytes): Chunks {
        val c = bytes.cursor()
        if (c.ascii(8) != "CSFCHUNK") throw IOException("CLIP ではありません")
        c.seek(HEADER)
        var sqlite: LongRange? = null
        val external = HashMap<String, LongRange>()
        while (c.position + 16 <= bytes.size) {
            if (c.ascii(4) != "CHNK") break
            val type = c.ascii(4)
            val size = c.u64()
            val start = c.position
            /** A damaged size (negative, or past the end) would send the scan backwards for ever. */
            if (size < 0 || size > bytes.size - start) break
            when (type) {
                "SQLi" -> sqlite = start until start + size
                "Exta" -> {
                    val idLength = c.u64()
                    if (idLength in 1..256) {
                        val id = c.ascii(idLength.toInt()).trimEnd('\u0000')
                        val dataSize = c.u64()
                        external[id] = c.position until minOf(c.position + dataSize, start + size)
                    }
                }
            }
            c.seek(start + size)
        }
        return Chunks(sqlite, external)
    }

    /**
     * @param openDatabase opens the database bytes copied to a file.
     * @param work a folder for that copy; it is removed when the document is closed.
     * @param decodePng turns CanvasPreview's PNG into straight ARGB (width, height, pixels); null without one.
     */
    fun read(
        file: File,
        work: File,
        openDatabase: (File) -> ClipDatabase,
        decodePng: (ByteArray) -> Triple<Int, Int, IntArray>?,
    ): LayerDoc {
        val bytes = FileBytes(file)
        var copy: File? = null
        try {
            val chunks = scanChunks(bytes)
            val range = chunks.sqlite ?: throw IOException("データベースが見つかりません")
            work.mkdirs()
            copy = File(work, "clip-${System.nanoTime()}.sqlite")
            copy.outputStream().use { out ->
                val buffer = ByteArray(1 shl 20)
                var at = range.first
                val end = range.last + 1
                while (at < end) {
                    val n = minOf(buffer.size.toLong(), end - at).toInt()
                    bytes.read(at, buffer, 0, n)
                    out.write(buffer, 0, n)
                    at += n
                }
            }
            val db = openDatabase(copy)
            val doc = try {
                build(db, bytes, chunks, decodePng)
            } finally {
                db.close()
            }
            val dbFile = copy
            return LayerDoc(
                width = doc.width,
                height = doc.height,
                layers = doc.layers,
                format = LayerDoc.Format.CLIP,
                merged = doc.merged,
                limitation = doc.limitation,
                resources = Closeable {
                    bytes.close()
                    dbFile.delete()
                },
            )
        } catch (error: Throwable) {
            bytes.close()
            copy?.delete()
            throw error
        }
    }

    private class Built(val width: Int, val height: Int, val layers: List<LayerNode>, val merged: LayerPixels?, val limitation: String?)

    private fun Map<String, Any?>.long(key: String): Long = when (val v = this[key]) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: 0L
        else -> 0L
    }

    private fun Map<String, Any?>.text(key: String): String? = when (val v = this[key]) {
        is String -> v
        is ByteArray -> String(v, Charsets.UTF_8)
        null -> null
        else -> v.toString()
    }

    private fun build(
        db: ClipDatabase,
        bytes: FileBytes,
        chunks: Chunks,
        decodePng: (ByteArray) -> Triple<Int, Int, IntArray>?,
    ): Built {
        val tables = db.tables()
        val canvas = db.rows("Canvas").firstOrNull() ?: throw IOException("キャンバスの情報がありません")
        val width = (canvas["CanvasWidth"] as? Number)?.toDouble()?.toInt() ?: 0
        val height = (canvas["CanvasHeight"] as? Number)?.toDouble()?.toInt() ?: 0
        if (width <= 0 || height <= 0) throw IOException("キャンバスの大きさが読めません")
        val rootId = canvas.long("CanvasRootFolder")

        val layers = db.rows("Layer").associateBy { it.long("MainId") }
        val mipmaps = if ("Mipmap" in tables) db.rows("Mipmap").associateBy { it.long("MainId") } else emptyMap()
        val infos = if ("MipmapInfo" in tables) db.rows("MipmapInfo").associateBy { it.long("MainId") } else emptyMap()
        val offscreens = if ("Offscreen" in tables) db.rows("Offscreen").associateBy { it.long("MainId") } else emptyMap()

        fun offscreenOf(mipmapId: Long): Map<String, Any?>? {
            val mipmap = mipmaps[mipmapId] ?: return null
            val info = infos[mipmap.long("BaseMipmapInfo")] ?: return null
            return offscreens[info.long("Offscreen")]
        }

        fun tiles(offscreen: Map<String, Any?>, left: Int, top: Int): ClipTiles? {
            val attribute = offscreen["Attribute"] as? ByteArray ?: return null
            val id = offscreen.text("BlockData")?.trimEnd('\u0000') ?: return null
            val range = chunks.external[id] ?: return null
            val size = OffscreenSize.parse(attribute) ?: return null
            return ClipTiles(bytes, range, size, left, top)
        }

        var nextId = 1
        val seen = HashSet<Long>()

        fun childrenOf(folder: Map<String, Any?>): List<Long> {
            val out = mutableListOf<Long>()
            var child = folder.long("LayerFirstChildIndex")
            while (child != 0L && child in layers && seen.add(child)) {
                out += child
                child = layers.getValue(child).long("LayerNextIndex")
            }
            /** The chain runs from the top of the layer palette down; paint order is the other way. */
            return out.asReversed()
        }

        fun node(id: Long): LayerNode {
            val row = layers.getValue(id)
            val name = row.text("LayerName").orEmpty()
            val visible = row.long("LayerVisibility") and 1L != 0L
            val opacity = (row.long("LayerOpacity").coerceIn(0, 256) * 255 / 256).toInt()
            val blend = clipBlend(row.long("LayerComposite").toInt())
            val clipped = row.long("LayerClip") != 0L
            val ox = (row.long("LayerOffsetX") + row.long("LayerRenderOffscrOffsetX")).toInt()
            val oy = (row.long("LayerOffsetY") + row.long("LayerRenderOffscrOffsetY")).toInt()
            val mask = offscreenOf(row.long("LayerLayerMaskMipmap"))?.let { off ->
                val mx = (row.long("LayerOffsetX") + row.long("LayerMaskOffscrOffsetX")).toInt()
                val my = (row.long("LayerOffsetY") + row.long("LayerMaskOffscrOffsetY")).toInt()
                tiles(off, mx, my)?.let(::ClipMask)
            }
            if (row.long("LayerFolder") != 0L) {
                return LayerNode.Group(
                    id = nextId++,
                    name = name,
                    visible = visible,
                    opacity = opacity,
                    blend = blend,
                    clipped = clipped,
                    children = childrenOf(row).map(::node),
                    mask = mask,
                )
            }
            val pixels: LayerPixels? = offscreenOf(row.long("LayerRenderMipmap"))?.let { tiles(it, ox, oy) }?.let(::ClipLayerPixels)
                ?: paperColour(row)?.let { SolidPixels(Box(0, 0, width, height), it) }
            if (pixels == null) {
                return LayerNode.Other(nextId++, name, visible, opacity, blend, clipped, "画素のないレイヤー")
            }
            return LayerNode.Pixels(nextId++, name, visible, opacity, blend, clipped, pixels = pixels, mask = mask)
        }

        val root = layers[rootId] ?: throw IOException("レイヤーの一覧が読めません")
        seen += rootId
        val tree = childrenOf(root).map(::node)

        val merged = if ("CanvasPreview" in tables) {
            db.rows("CanvasPreview").firstOrNull()?.let { (it["ImageData"] as? ByteArray) }?.let(decodePng)
                ?.let { (w, h, argb) -> ScaledPixels(Box(0, 0, width, height), w, h, argb) }
        } else {
            null
        }
        return Built(width, height, tree, merged, if (tree.isEmpty()) "レイヤーがありません" else null)
    }

    /** A paper layer: one colour over the whole canvas. Colours are stored 8, 16 or 32 bits wide. */
    private fun paperColour(row: Map<String, Any?>): Int? {
        if (row.long("DrawColorEnable") == 0L) return null
        fun c(key: String): Int {
            val v = row.long(key)
            return when {
                v <= 255 -> v.toInt()
                v <= 65535 -> (v / 257).toInt()
                else -> (v / 16843009L).toInt().coerceIn(0, 255)
            }
        }
        return (255 shl 24) or (c("DrawColorMainRed") shl 16) or (c("DrawColorMainGreen") shl 8) or c("DrawColorMainBlue")
    }

    /**
     * CLIP STUDIO's blend numbers, in the order of its blend menu, 30 being
     * a folder's "pass through". Unknown numbers draw as normal.
     */
    fun clipBlend(value: Int): Blend = when (value) {
        0 -> Blend.NORMAL
        1 -> Blend.DARKEN
        2 -> Blend.MULTIPLY
        3 -> Blend.COLOR_BURN
        4 -> Blend.LINEAR_BURN
        5 -> Blend.SUBTRACT
        6 -> Blend.LIGHTEN
        7 -> Blend.SCREEN
        8, 9 -> Blend.COLOR_DODGE
        10, 11 -> Blend.LINEAR_DODGE
        12 -> Blend.OVERLAY
        13 -> Blend.SOFT_LIGHT
        14 -> Blend.HARD_LIGHT
        15 -> Blend.DIFFERENCE
        16 -> Blend.VIVID_LIGHT
        17 -> Blend.LINEAR_LIGHT
        18 -> Blend.PIN_LIGHT
        19 -> Blend.HARD_MIX
        20 -> Blend.EXCLUSION
        21 -> Blend.DARKER_COLOR
        22 -> Blend.LIGHTER_COLOR
        23 -> Blend.DIVIDE
        24 -> Blend.HUE
        25 -> Blend.SATURATION
        26 -> Blend.COLOR
        27 -> Blend.LUMINOSITY
        30 -> Blend.PASS_THROUGH
        else -> Blend.NORMAL
    }

    const val HEADER = 24L
    const val TILE = 256
}

/** The bitmap size an Offscreen's Attribute describes. */
data class OffscreenSize(val width: Int, val height: Int, val columns: Int, val rows: Int) {
    companion object {
        private val PARAMETER = "Parameter".toByteArray(Charsets.UTF_16BE)

        /** The four numbers right after the UTF-16 word "Parameter": width, height, tiles across, tiles down. */
        fun parse(attribute: ByteArray): OffscreenSize? {
            val at = indexOf(attribute, PARAMETER).takeIf { it >= 0 } ?: return null
            var i = at + PARAMETER.size
            fun next(): Int {
                if (i + 4 > attribute.size) return -1
                val v = ((attribute[i].toInt() and 0xFF) shl 24) or ((attribute[i + 1].toInt() and 0xFF) shl 16) or
                    ((attribute[i + 2].toInt() and 0xFF) shl 8) or (attribute[i + 3].toInt() and 0xFF)
                i += 4
                return v
            }
            val w = next()
            val h = next()
            val cols = next()
            val rows = next()
            if (w <= 0 || h <= 0 || cols <= 0 || rows <= 0) return null
            return OffscreenSize(w, h, cols, rows)
        }

        fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int = 0): Int {
            outer@ for (i in from..haystack.size - needle.size) {
                for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
                return i
            }
            return -1
        }
    }
}

/**
 * The tiles of one stored bitmap. Where each tile's zlib data lies is found
 * once, by the markers around it; a row of tiles is unpacked when its rows
 * are wanted and kept until the next row of tiles.
 */
class ClipTiles(
    private val bytes: FileBytes,
    private val range: LongRange,
    val size: OffscreenSize,
    val left: Int,
    val top: Int,
) {
    val bounds = Box(left, top, left + size.width, top + size.height)

    private class Ref(val offset: Long, val end: Long)

    private val refs: Array<Ref?> by lazy { locate() }

    /**
     * Tiles start counting at the top left, row by row. The chunk is read
     * once, a window at a time: a layer's chunk can be tens of megabytes.
     */
    private fun locate(): Array<Ref?> {
        val count = size.columns * size.rows
        val out = arrayOfNulls<Ref>(count)
        val chunkEnd = range.last + 1
        var index = 0
        var at = range.first
        val head = ByteArray(HEAD_SEARCH)
        while (index < count) {
            val begin = find(BEGIN, at, chunkEnd)
            if (begin < 0) break
            val afterBegin = begin + BEGIN.size
            val end = find(END, afterBegin, chunkEnd).let { if (it < 0) chunkEnd else it }
            /** The packed tile, if there is one, starts with a zlib header shortly after the begin marker. */
            val n = minOf(HEAD_SEARCH.toLong(), end - afterBegin).toInt()
            if (n > 2) {
                bytes.read(afterBegin, head, 0, n)
                var z = 0
                while (z + 1 < n) {
                    val cmf = head[z].toInt() and 0xFF
                    val flg = head[z + 1].toInt() and 0xFF
                    if (cmf == 0x78 && ((cmf shl 8) or flg) % 31 == 0) break
                    z++
                }
                if (z + 1 < n) out[index] = Ref(afterBegin + z, end)
            }
            index++
            at = end
        }
        return out
    }

    /** Where [needle] next starts in [from, to), or -1. */
    private fun find(needle: ByteArray, from: Long, to: Long): Long {
        val window = ByteArray(WINDOW)
        var start = from
        while (start + needle.size <= to) {
            val n = minOf(WINDOW.toLong(), to - start).toInt()
            bytes.read(start, window, 0, n)
            var i = 0
            val last = n - needle.size
            outer@ while (i <= last) {
                if (window[i] == needle[0]) {
                    for (j in 1 until needle.size) if (window[i + j] != needle[j]) {
                        i++
                        continue@outer
                    }
                    return start + i
                }
                i++
            }
            if (n < WINDOW) break
            start += (n - needle.size + 1).toLong()
        }
        return -1
    }

    private var cachedRow = -1
    private var cachedTiles: Array<IntArray?> = emptyArray()

    @Synchronized
    fun release() {
        cachedRow = -1
        cachedTiles = emptyArray()
    }

    /** Rows of tile row [tileRow] as premultiplied ARGB; null where a tile is empty. */
    @Synchronized
    private fun tileRow(tileRow: Int, decode: (ByteArray) -> IntArray?): Array<IntArray?> {
        if (tileRow == cachedRow) return cachedTiles
        val row = Array(size.columns) { col ->
            val ref = refs.getOrNull(tileRow * size.columns + col) ?: return@Array null
            val packed = ByteArray((ref.end - ref.offset).toInt())
            bytes.read(ref.offset, packed)
            inflate(packed)?.let(decode)
        }
        cachedRow = tileRow
        cachedTiles = row
        return row
    }

    /** Fills rows [y0, y1) (document rows) into [out], [bounds].width wide, using [decode] per tile. */
    fun fill(y0: Int, y1: Int, decode: (ByteArray) -> IntArray?, put: (tile: IntArray?, tx: Int, srcIndex: Int, outIndex: Int, count: Int) -> Unit) {
        val w = size.width
        for (y in y0 until y1) {
            val ly = y - top
            val tr = ly / ClipReader.TILE
            val tiles = tileRow(tr, decode)
            val inTile = ly - tr * ClipReader.TILE
            for (col in 0 until size.columns) {
                val x0 = col * ClipReader.TILE
                if (x0 >= w) break
                val count = minOf(ClipReader.TILE, w - x0)
                put(tiles[col], col, inTile * ClipReader.TILE, (y - y0) * w + x0, count)
            }
        }
    }

    companion object {
        private const val WINDOW = 1 shl 20
        private const val HEAD_SEARCH = 128
        private val BEGIN = "BlockDataBeginChunk".toByteArray(Charsets.UTF_16BE)
        private val END = "BlockDataEndChunk".toByteArray(Charsets.UTF_16BE)

        fun inflate(packed: ByteArray): ByteArray? = runCatching {
            val inflater = Inflater()
            try {
                inflater.setInput(packed)
                val out = java.io.ByteArrayOutputStream(ClipReader.TILE * ClipReader.TILE * 5)
                val buffer = ByteArray(64 * 1024)
                while (!inflater.finished()) {
                    val n = inflater.inflate(buffer)
                    if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                    /** No real tile is bigger: a crafted one cannot fill the memory. */
                    if (out.size() + n > MAX_TILE_BYTES) return@runCatching null
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            } finally {
                inflater.end()
            }
        }.getOrNull()

        private const val PLANE = ClipReader.TILE * ClipReader.TILE
        private const val MAX_TILE_BYTES = PLANE * 5

        /**
         * A colour tile: an alpha plane, then BGRA. A grey tile: alpha, then
         * grey. A one-plane tile: alpha of black. A 1-bit tile: black where set.
         */
        fun decodeColour(raw: ByteArray): IntArray? {
            val out = IntArray(PLANE)
            when (raw.size) {
                PLANE * 5 -> for (i in 0 until PLANE) {
                    val a = raw[i].toInt() and 0xFF
                    if (a == 0) continue
                    val o = PLANE + i * 4
                    out[i] = premultiplied(a, raw[o + 2].toInt() and 0xFF, raw[o + 1].toInt() and 0xFF, raw[o].toInt() and 0xFF)
                }
                PLANE * 4 -> for (i in 0 until PLANE) {
                    val o = i * 4
                    val a = raw[o + 3].toInt() and 0xFF
                    if (a == 0) continue
                    out[i] = premultiplied(a, raw[o + 2].toInt() and 0xFF, raw[o + 1].toInt() and 0xFF, raw[o].toInt() and 0xFF)
                }
                PLANE * 2 -> for (i in 0 until PLANE) {
                    val a = raw[i].toInt() and 0xFF
                    if (a == 0) continue
                    val g = raw[PLANE + i].toInt() and 0xFF
                    out[i] = premultiplied(a, g, g, g)
                }
                PLANE -> for (i in 0 until PLANE) {
                    val a = raw[i].toInt() and 0xFF
                    if (a != 0) out[i] = a shl 24
                }
                PLANE / 8 -> for (i in 0 until PLANE) {
                    val bit = (raw[i / 8].toInt() shr (7 - i % 8)) and 1
                    if (bit != 0) out[i] = 0xFF000000.toInt()
                }
                else -> return null
            }
            return out
        }

        /** A mask tile: one byte per pixel (the first plane of a bigger tile). Stored in the low byte. */
        fun decodeMask(raw: ByteArray): IntArray? {
            if (raw.size < PLANE) return null
            return IntArray(PLANE) { raw[it].toInt() and 0xFF }
        }

        private fun premultiplied(a: Int, r: Int, g: Int, b: Int): Int =
            if (a == 255) (255 shl 24) or (r shl 16) or (g shl 8) or b
            else (a shl 24) or ((r * a + 127) / 255 shl 16) or ((g * a + 127) / 255 shl 8) or ((b * a + 127) / 255)
    }
}

/** A CLIP layer's colour tiles as layer pixels. */
class ClipLayerPixels(private val tiles: ClipTiles) : LayerPixels {
    override val bounds: Box get() = tiles.bounds

    override fun readRows(y0: Int, y1: Int, out: IntArray) {
        java.util.Arrays.fill(out, 0, (y1 - y0) * bounds.width, 0)
        tiles.fill(y0, y1, ClipTiles::decodeColour) { tile, _, src, dst, count ->
            if (tile != null) System.arraycopy(tile, src, out, dst, count)
        }
    }

    override fun release() = tiles.release()
}

/** A CLIP layer mask: shows the layer where it is 255. Outside the stored bitmap the layer shows. */
class ClipMask(private val tiles: ClipTiles) : MaskPixels {
    override val bounds: Box get() = tiles.bounds
    override val outside: Int = 255

    override fun readRows(y0: Int, y1: Int, out: ByteArray) {
        java.util.Arrays.fill(out, 0, (y1 - y0) * bounds.width, 0)
        tiles.fill(y0, y1, ClipTiles::decodeMask) { tile, _, src, dst, count ->
            if (tile != null) for (i in 0 until count) out[dst + i] = tile[src + i].toByte()
        }
    }
}

/** One colour over [bounds]: CLIP STUDIO's paper layer. */
class SolidPixels(override val bounds: Box, private val argb: Int) : LayerPixels {
    override fun readRows(y0: Int, y1: Int, out: IntArray) {
        java.util.Arrays.fill(out, 0, (y1 - y0) * bounds.width, argb)
    }
}

/** A small picture stretched over [bounds] (CLIP's canvas preview), nearest pixel. Straight ARGB in. */
class ScaledPixels(override val bounds: Box, private val w: Int, private val h: Int, straight: IntArray) : LayerPixels {
    private val argb = IntArray(straight.size) { i ->
        val p = straight[i]
        val a = p ushr 24
        if (a == 255) p
        else (a shl 24) or (((p shr 16 and 0xFF) * a + 127) / 255 shl 16) or (((p shr 8 and 0xFF) * a + 127) / 255 shl 8) or (((p and 0xFF) * a + 127) / 255)
    }

    override fun readRows(y0: Int, y1: Int, out: IntArray) {
        val bw = bounds.width
        for (y in y0 until y1) {
            val sy = ((y - bounds.top).toLong() * h / bounds.height).toInt().coerceIn(0, h - 1)
            for (x in 0 until bw) {
                val sx = (x.toLong() * w / bw).toInt().coerceIn(0, w - 1)
                out[(y - y0) * bw + x] = argb[sy * w + sx]
            }
        }
    }
}
