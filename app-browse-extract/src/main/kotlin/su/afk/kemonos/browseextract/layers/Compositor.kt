package su.afk.kemonos.browseextract.layers

/** Premultiplied ARGB pixels covering [box]. */
class Surface(val box: Box, val pixels: IntArray = IntArray(maxOf(0, box.width) * maxOf(0, box.height))) {
    val width: Int get() = box.width
}

/** A mask band covering [box]; [outside] elsewhere. */
class MaskPatch(val box: Box, val values: ByteArray, val outside: Int)

/**
 * Where the compositor gets layer pixels from, in its own coordinates:
 * reduced ones for the preview ([PreviewPixels]), bands at full size for
 * saving ([BandPixels]).
 */
interface PixelSupply {
    /** The layer's pixels over [area], its mask already applied. null: nothing there. */
    fun pixels(node: LayerNode.Pixels, area: Box): Surface?

    /** A group's own mask over [area]. null: none. */
    fun groupMask(node: LayerNode.Group, area: Box): MaskPatch?

    /** Where [node] can draw at all, in these coordinates. */
    fun boundsOf(node: LayerNode): Box
}

/**
 * Paints the visible layers bottom to top.
 *
 * Groups that pass through (the default in both programs) paint their
 * children straight onto what is under them; other groups paint into their
 * own surface first. A clipped layer paints onto its base only: the base and
 * its clipped layers are painted together, then mixed down with the base's
 * mode and opacity, as Photoshop does by default.
 */
class Compositor(private val supply: PixelSupply, private val visibility: Visibility) {

    fun paint(layers: List<LayerNode>, target: Surface) {
        paintList(layers, target)
    }

    private fun paintList(nodes: List<LayerNode>, dst: Surface) {
        var i = 0
        while (i < nodes.size) {
            val base = nodes[i]
            var j = i + 1
            while (j < nodes.size && nodes[j].clipped) j++
            if (visibility.isOn(base)) {
                val clips = nodes.subList(i + 1, j).filter { visibility.isOn(it) }
                if (clips.isEmpty()) {
                    paintNode(base, dst, base.blend, base.opacity, atop = false)
                } else {
                    val area = supply.boundsOf(base).intersect(dst.box)
                    if (!area.isEmpty) {
                        val group = Surface(area)
                        paintNode(base, group, Blend.NORMAL, 255, atop = false)
                        clips.forEach { clip -> paintNode(clip, group, clip.blend, clip.opacity, atop = true) }
                        mix(group, dst, base.blend.forMixing(), base.opacity, atop = false)
                    }
                }
            }
            i = j
        }
    }

    private fun paintNode(node: LayerNode, dst: Surface, blend: Blend, opacity: Int, atop: Boolean) {
        when (node) {
            is LayerNode.Pixels -> {
                val area = supply.boundsOf(node).intersect(dst.box)
                if (area.isEmpty) return
                val src = supply.pixels(node, area) ?: return
                mix(src, dst, blend.forMixing(), opacity * node.fillOpacity / 255, atop)
            }
            is LayerNode.Group -> {
                val passes = blend == Blend.PASS_THROUGH && opacity >= 255 && node.mask == null && !atop
                if (passes) {
                    paintList(node.children, dst)
                    return
                }
                val area = supply.boundsOf(node).intersect(dst.box)
                if (area.isEmpty) return
                val inner = Surface(area)
                paintList(node.children, inner)
                supply.groupMask(node, area)?.let { applyMask(inner, it) }
                mix(inner, dst, blend.forMixing(), opacity, atop)
            }
            is LayerNode.Other -> Unit
        }
    }

    private fun Blend.forMixing(): Blend = if (this == Blend.PASS_THROUGH) Blend.NORMAL else this

    /** [src] onto [dst] where they overlap. */
    private fun mix(src: Surface, dst: Surface, blend: Blend, opacity: Int, atop: Boolean) {
        if (opacity <= 0) return
        val area = src.box.intersect(dst.box)
        if (area.isEmpty) return
        val sw = src.width
        val dw = dst.width
        for (y in area.top until area.bottom) {
            var si = (y - src.box.top) * sw + (area.left - src.box.left)
            var di = (y - dst.box.top) * dw + (area.left - dst.box.left)
            for (x in area.left until area.right) {
                val s = src.pixels[si]
                if (s ushr 24 != 0) dst.pixels[di] = Blending.blend(dst.pixels[di], s, opacity, blend, atop)
                si++
                di++
            }
        }
    }

    private fun applyMask(surface: Surface, mask: MaskPatch) {
        val w = surface.width
        for (y in surface.box.top until surface.box.bottom) {
            for (x in surface.box.left until surface.box.right) {
                val i = (y - surface.box.top) * w + (x - surface.box.left)
                val p = surface.pixels[i]
                if (p ushr 24 == 0) continue
                val m = maskValue(mask, x, y)
                if (m < 255) surface.pixels[i] = scale(p, m)
            }
        }
    }

    companion object {
        fun maskValue(mask: MaskPatch, x: Int, y: Int): Int {
            val b = mask.box
            if (x < b.left || x >= b.right || y < b.top || y >= b.bottom) return mask.outside
            return mask.values[(y - b.top) * b.width + (x - b.left)].toInt() and 0xFF
        }

        /** A premultiplied pixel times m/255. */
        fun scale(p: Int, m: Int): Int {
            if (m >= 255) return p
            if (m <= 0) return 0
            fun s(c: Int) = (c * m + 127) / 255
            return (s(p ushr 24) shl 24) or (s((p shr 16) and 0xFF) shl 16) or (s((p shr 8) and 0xFF) shl 8) or s(p and 0xFF)
        }

        /** The area a node can draw in, in document pixels: its pixels, or its children's. */
        fun documentBounds(node: LayerNode): Box = when (node) {
            is LayerNode.Pixels -> node.pixels?.bounds ?: Box.EMPTY
            is LayerNode.Group -> node.children.map(::documentBounds).filterNot { it.isEmpty }
                .reduceOrNull { a, b -> Box(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }
                ?: Box.EMPTY
            is LayerNode.Other -> Box.EMPTY
        }
    }
}

/**
 * Layer pixels shrunk by [scale] for the screen, read once per layer and
 * kept. A pixel of the preview is the average of the [scale]×[scale] block it
 * stands for (at most 4×4 of them are sampled), so line art does not break up.
 */
class PreviewPixels(private val doc: LayerDoc, val scale: Int) : PixelSupply {
    val width: Int = ceilDiv(doc.width, scale)
    val height: Int = ceilDiv(doc.height, scale)

    private val cache = java.util.concurrent.ConcurrentHashMap<Int, Holder>()
    private val bounds = java.util.concurrent.ConcurrentHashMap<Int, Box>()

    private class Holder(val surface: Surface?)

    fun isLoaded(node: LayerNode.Pixels): Boolean = cache.containsKey(node.id)

    /** The layer's shrunk pixels once read ([load]); null before, or when it has none. */
    fun surfaceOf(node: LayerNode.Pixels): Surface? = cache[node.id]?.surface

    /** Reads the layer now (call off the main thread). */
    fun load(node: LayerNode.Pixels) {
        cache.getOrPut(node.id) { Holder(decode(node)) }
    }

    override fun pixels(node: LayerNode.Pixels, area: Box): Surface? = cache.getOrPut(node.id) { Holder(decode(node)) }.surface

    override fun groupMask(node: LayerNode.Group, area: Box): MaskPatch? {
        val mask = node.mask ?: return null
        return groupMaskCache.getOrPut(node.id) { reduceMask(mask) }
    }

    private val groupMaskCache = java.util.concurrent.ConcurrentHashMap<Int, MaskPatch>()

    override fun boundsOf(node: LayerNode): Box = bounds.getOrPut(node.id) { reduce(Compositor.documentBounds(node)) }

    private fun reduce(b: Box): Box =
        if (b.isEmpty) Box.EMPTY
        else Box(Math.floorDiv(b.left, scale), Math.floorDiv(b.top, scale), ceilDiv(b.right, scale), ceilDiv(b.bottom, scale))

    private fun sampleRows(y0: Int, y1: Int): IntArray {
        val n = y1 - y0
        if (n <= 4) return IntArray(n) { y0 + it }
        return IntArray(4) { y0 + (it * 2 + 1) * n / 8 }
    }

    private fun decode(node: LayerNode.Pixels): Surface? {
        val source = node.pixels ?: return null
        val b = source.bounds.intersect(Box(0, 0, doc.width, doc.height))
        if (b.isEmpty) return null
        val rb = reduce(b)
        val out = IntArray(rb.width * rb.height)
        val w = source.bounds.width
        val row = IntArray(w)
        val sums = LongArray(rb.width * 4)
        val maskRow = node.mask?.let { ByteArray(it.bounds.width) }
        /** Rows are read in bands: one read of the file for many rows, not one per row. */
        var bandTop = 0
        var bandBottom = 0
        var band = IntArray(0)
        fun rowAt(sy: Int): IntArray {
            if (sy < bandTop || sy >= bandBottom) {
                bandTop = sy
                bandBottom = if (scale <= 4) minOf(b.bottom, sy + BAND_ROWS) else sy + 1
                if (band.size < (bandBottom - bandTop) * w) band = IntArray((bandBottom - bandTop) * w)
                source.readRows(bandTop, bandBottom, band)
            }
            System.arraycopy(band, (sy - bandTop) * w, row, 0, w)
            node.mask?.let { mask -> applyMaskRow(row, source.bounds, sy, mask, maskRow!!) }
            return row
        }
        for (oy in rb.top until rb.bottom) {
            val sy0 = maxOf(b.top, oy * scale)
            val sy1 = minOf(b.bottom, (oy + 1) * scale)
            if (sy1 <= sy0) continue
            java.util.Arrays.fill(sums, 0L)
            val rows = sampleRows(sy0, sy1)
            for (sy in rows) {
                rowAt(sy)
                for (sx in b.left until b.right) {
                    val p = row[sx - source.bounds.left]
                    if (p == 0) continue
                    val k = (sx / scale - rb.left) * 4
                    sums[k] += (p ushr 24).toLong()
                    sums[k + 1] += ((p shr 16) and 0xFF).toLong()
                    sums[k + 2] += ((p shr 8) and 0xFF).toLong()
                    sums[k + 3] += (p and 0xFF).toLong()
                }
            }
            /**
             * Average over the whole block the preview pixel stands for: a
             * block the layer only half covers comes out half clear. Each
             * sampled row stands for (layer rows in the block) / (samples).
             */
            val blockH = (minOf(doc.height, (oy + 1) * scale) - oy * scale).toLong()
            val base = (oy - rb.top) * rb.width
            for (ox in 0 until rb.width) {
                val k = ox * 4
                if (sums[k] == 0L) continue
                val absX = ox + rb.left
                val blockW = (minOf(doc.width, (absX + 1) * scale) - absX * scale).toLong()
                val num = (sy1 - sy0).toLong()
                val den = maxOf(1L, rows.size * blockH * blockW)
                val half = den / 2
                val a = ((sums[k] * num + half) / den).toInt().coerceIn(0, 255)
                val r = ((sums[k + 1] * num + half) / den).toInt().coerceIn(0, a)
                val g = ((sums[k + 2] * num + half) / den).toInt().coerceIn(0, a)
                val bl = ((sums[k + 3] * num + half) / den).toInt().coerceIn(0, a)
                out[base + ox] = (a shl 24) or (r shl 16) or (g shl 8) or bl
            }
        }
        source.release()
        return Surface(rb, out)
    }

    private fun reduceMask(mask: MaskPixels): MaskPatch {
        val b = mask.bounds.intersect(Box(0, 0, doc.width, doc.height))
        if (b.isEmpty) return MaskPatch(Box.EMPTY, ByteArray(0), mask.outside)
        val rb = reduce(b)
        val out = ByteArray(rb.width * rb.height)
        val row = ByteArray(mask.bounds.width)
        val sums = LongArray(rb.width)
        val counts = IntArray(rb.width)
        for (oy in rb.top until rb.bottom) {
            val sy0 = maxOf(b.top, oy * scale)
            val sy1 = minOf(b.bottom, (oy + 1) * scale)
            if (sy1 <= sy0) continue
            java.util.Arrays.fill(sums, 0L)
            java.util.Arrays.fill(counts, 0)
            for (sy in sampleRows(sy0, sy1)) {
                mask.readRows(sy, sy + 1, row)
                for (sx in b.left until b.right) {
                    val k = sx / scale - rb.left
                    sums[k] += (row[sx - mask.bounds.left].toInt() and 0xFF).toLong()
                    counts[k]++
                }
            }
            val base = (oy - rb.top) * rb.width
            for (ox in 0 until rb.width) if (counts[ox] > 0) out[base + ox] = (sums[ox] / counts[ox]).toInt().toByte()
        }
        return MaskPatch(rb, out, mask.outside)
    }

    companion object {
        private const val BAND_ROWS = 64

        fun ceilDiv(a: Int, b: Int): Int = -Math.floorDiv(-a, b)

        /** A layer row with its mask applied, both at full size. */
        fun applyMaskRow(row: IntArray, rowBounds: Box, y: Int, mask: MaskPixels, buffer: ByteArray) {
            val mb = mask.bounds
            val inside = y >= mb.top && y < mb.bottom
            if (inside) mask.readRows(y, y + 1, buffer)
            for (x in rowBounds.left until rowBounds.right) {
                val i = x - rowBounds.left
                val p = row[i]
                if (p == 0) continue
                val m = if (inside && x >= mb.left && x < mb.right) buffer[x - mb.left].toInt() and 0xFF else mask.outside
                if (m < 255) row[i] = Compositor.scale(p, m)
            }
        }
    }
}

/** Full-size pixels of the rows in [band], read from the file as they are needed: for saving. */
class BandPixels(private val doc: LayerDoc, private val band: Box) : PixelSupply {

    override fun pixels(node: LayerNode.Pixels, area: Box): Surface? {
        val source = node.pixels ?: return null
        val rows = source.bounds.intersect(band)
        if (rows.isEmpty) return null
        val box = Box(source.bounds.left, rows.top, source.bounds.right, rows.bottom)
        val out = IntArray(box.width * box.height)
        source.readRows(rows.top, rows.bottom, out)
        source.release()
        node.mask?.let { mask ->
            val buffer = ByteArray(mask.bounds.width)
            val row = IntArray(box.width)
            for (y in rows.top until rows.bottom) {
                System.arraycopy(out, (y - rows.top) * box.width, row, 0, box.width)
                PreviewPixels.applyMaskRow(row, source.bounds, y, mask, buffer)
                System.arraycopy(row, 0, out, (y - rows.top) * box.width, box.width)
            }
        }
        return Surface(box, out)
    }

    override fun groupMask(node: LayerNode.Group, area: Box): MaskPatch? {
        val mask = node.mask ?: return null
        val rows = mask.bounds.intersect(area)
        if (rows.isEmpty) return MaskPatch(Box.EMPTY, ByteArray(0), mask.outside)
        val box = Box(mask.bounds.left, rows.top, mask.bounds.right, rows.bottom)
        val values = ByteArray(box.width * box.height)
        mask.readRows(rows.top, rows.bottom, values)
        return MaskPatch(box, values, mask.outside)
    }

    override fun boundsOf(node: LayerNode): Box = Compositor.documentBounds(node)
}
