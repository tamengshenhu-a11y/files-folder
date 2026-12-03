package su.afk.kemonos.browseextract

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.browseextract.layers.Blend
import su.afk.kemonos.browseextract.layers.Box
import su.afk.kemonos.browseextract.layers.Compositor
import su.afk.kemonos.browseextract.layers.LayerDoc
import su.afk.kemonos.browseextract.layers.LayerExport
import su.afk.kemonos.browseextract.layers.LayerNode
import su.afk.kemonos.browseextract.layers.PreviewPixels
import su.afk.kemonos.browseextract.layers.PsdChannel
import su.afk.kemonos.browseextract.layers.PsdReader
import su.afk.kemonos.browseextract.layers.Surface
import su.afk.kemonos.browseextract.layers.Visibility
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.Deflater
import javax.imageio.ImageIO

/** PSD reading and layer painting, on files made here (no real artwork). */
class LayersTest {

    private val red = argb(255, 255, 0, 0)
    private val green = argb(255, 0, 255, 0)
    private val white = argb(255, 255, 255, 255)
    private val halfBlue = argb(128, 0, 0, 255)

    // ---- reading ------------------------------------------------------------------------------

    @Test
    fun `layers, names, flags and groups are read as saved`() {
        val doc = open(
            psd(
                4, 4,
                layer("背景", 0, 0, 4, 4, fill(16, red)),
                divider(),
                layer("服", 1, 1, 2, 2, fill(4, green), hidden = true, blend = "mul ", opacity = 200),
                layer("線画", 0, 0, 4, 1, fill(4, white), clipping = true),
                group("キャラ", "pass"),
            ),
        )

        assertEquals(4, doc.width)
        assertEquals(2, doc.layers.size)
        val background = doc.layers[0] as LayerNode.Pixels
        assertEquals("背景", background.name)
        val character = doc.layers[1] as LayerNode.Group
        assertEquals("キャラ", character.name)
        assertEquals(Blend.PASS_THROUGH, character.blend)
        val clothes = character.children[0] as LayerNode.Pixels
        assertEquals("服", clothes.name)
        assertEquals(false, clothes.visible)
        assertEquals(Blend.MULTIPLY, clothes.blend)
        assertEquals(200, clothes.opacity)
        assertEquals(true, character.children[1].clipped)
        assertNull(doc.limitation)
        doc.close()
    }

    @Test
    fun `pixels read the same whichever way the rows are packed`() {
        val w = 37
        val h = 5
        val pixels = IntArray(w * h) { i -> argb(if (i % 7 == 0) 0 else 255, i * 3 % 256, i * 5 % 256, (i * 11 + 7) % 256) }
        listOf(PsdReader.RAW, PsdReader.RLE, PsdReader.ZIP, PsdReader.ZIP_PREDICTED).forEach { compression ->
            val doc = open(psd(w, h, layer("x", 0, 0, w, h, pixels, compression = compression)))
            val layer = doc.layers.single() as LayerNode.Pixels
            val out = IntArray(w * h)
            layer.pixels!!.readRows(0, h, out)
            assertArrayEquals("compression $compression", pixels.map(::premultiply).toIntArray(), out)
            /** A band in the middle, read on its own. */
            val band = IntArray(w * 2)
            layer.pixels!!.readRows(2, 4, band)
            assertArrayEquals(pixels.copyOfRange(2 * w, 4 * w).map(::premultiply).toIntArray(), band)
            doc.close()
        }
    }

    @Test
    fun `PackBits as Photoshop writes it`() {
        /** Apple's example: literal and repeated runs. */
        val packed = byteArrayOf(0xFE.toByte(), 0xAA.toByte(), 0x02, 0x80.toByte(), 0x00, 0x2A, 0xFD.toByte(), 0xAA.toByte(), 0x03, 0x80.toByte(), 0x00, 0x2A, 0x22, 0xF7.toByte(), 0xAA.toByte())
        val out = ByteArray(24)
        PsdChannel.unpackBits(packed, 0, packed.size, out)
        val expected = byteArrayOf(
            0xAA.toByte(), 0xAA.toByte(), 0xAA.toByte(), 0x80.toByte(), 0x00, 0x2A, 0xAA.toByte(), 0xAA.toByte(), 0xAA.toByte(), 0xAA.toByte(),
            0x80.toByte(), 0x00, 0x2A, 0x22, 0xAA.toByte(), 0xAA.toByte(), 0xAA.toByte(), 0xAA.toByte(), 0xAA.toByte(), 0xAA.toByte(),
            0xAA.toByte(), 0xAA.toByte(), 0xAA.toByte(), 0xAA.toByte(),
        )
        assertArrayEquals(expected, out)
    }

    // ---- painting -----------------------------------------------------------------------------

    @Test
    fun `half-clear blue over red, and a hidden layer stays out until turned on`() {
        val doc = open(
            psd(
                2, 1,
                layer("bg", 0, 0, 2, 1, fill(2, red)),
                layer("blue", 0, 0, 1, 1, intArrayOf(halfBlue)),
                layer("green", 1, 0, 1, 1, intArrayOf(green), hidden = true),
            ),
        )
        val saved = paint(doc, Visibility())
        assertEquals(argb(255, 127, 0, 128), saved[0])
        assertEquals(red, saved[1])

        val greenNode = doc.layers[2]
        val toggled = paint(doc, Visibility().with(greenNode, true))
        assertEquals(green, toggled[1])
        doc.close()
    }

    @Test
    fun `a clipped layer shows only where its base is`() {
        val doc = open(
            psd(
                3, 1,
                layer("bg", 0, 0, 3, 1, fill(3, red)),
                layer("base", 1, 0, 1, 1, intArrayOf(white)),
                layer("clip", 0, 0, 3, 1, fill(3, green), clipping = true),
            ),
        )
        val out = paint(doc, Visibility())
        assertEquals(red, out[0])
        assertEquals(green, out[1])
        assertEquals(red, out[2])

        /** Base turned off: its clipped layers go with it. */
        val off = paint(doc, Visibility().with(doc.layers[1], false))
        assertEquals(red, off[1])
        doc.close()
    }

    @Test
    fun `a group's opacity applies to the group as a whole, and pass-through lets multiply reach the background`() {
        val doc = open(
            psd(
                2, 1,
                layer("bg", 0, 0, 2, 1, intArrayOf(red, argb(255, 200, 200, 200))),
                divider(),
                layer("white", 0, 0, 1, 1, intArrayOf(white)),
                group("half", "norm", opacity = 128),
                divider(),
                layer("darken", 1, 0, 1, 1, intArrayOf(argb(255, 128, 128, 128)), blend = "mul "),
                group("pass", "pass"),
            ),
        )
        val out = paint(doc, Visibility())
        assertEquals(argb(255, 255, 128, 128), out[0])
        /** 200 × 128 / 255 ≈ 100. */
        assertEquals(argb(255, 100, 100, 100), out[1])
        doc.close()
    }

    @Test
    fun `a layer mask hides what it covers`() {
        val doc = open(
            psd(
                2, 1,
                layer("bg", 0, 0, 2, 1, fill(2, red)),
                layer("masked", 0, 0, 2, 1, fill(2, green), mask = Mask(0, 0, 1, 1, values = byteArrayOf(0), outside = 255)),
            ),
        )
        val out = paint(doc, Visibility())
        assertEquals("mask 0 inside its rectangle", red, out[0])
        assertEquals("outside the rectangle the default colour (255) shows the layer", green, out[1])
        doc.close()
    }

    @Test
    fun `the preview averages each block`() {
        val doc = open(psd(2, 2, layer("x", 0, 0, 2, 2, intArrayOf(white, 0, 0, 0))))
        val preview = PreviewPixels(doc, 2)
        val surface = Surface(Box(0, 0, preview.width, preview.height))
        Compositor(preview, Visibility()).paint(doc.layers, surface)
        assertEquals(1, preview.width)
        /** One white pixel in four: a quarter covered. */
        assertEquals(argb(64, 64, 64, 64), surface.pixels[0])
        doc.close()
    }

    @Test
    fun `the preview covers the picture to its last row and column at every scale`() {
        val doc = open(psd(10, 7, layer("bg", 0, 0, 10, 7, fill(70, red))))
        listOf(1, 2, 3, 4, 5).forEach { scale ->
            val preview = PreviewPixels(doc, scale)
            val surface = Surface(Box(0, 0, preview.width, preview.height))
            Compositor(preview, Visibility()).paint(doc.layers, surface)
            surface.pixels.forEachIndexed { i, p ->
                assertEquals("scale $scale pixel ${i % preview.width},${i / preview.width}", 255, p ushr 24)
            }
        }
        doc.close()
    }

    @Test
    fun `saving writes the chosen layers at full size as a PNG`() {
        val doc = open(
            psd(
                300, 270,
                layer("bg", 0, 0, 300, 270, fill(300 * 270, red)),
                layer("box", 10, 260, 20, 10, fill(200, halfBlue)),
            ),
        )
        val out = ByteArrayOutputStream()
        assertTrue(LayerExport.writePng(doc, Visibility(), out))
        val image = ImageIO.read(out.toByteArray().inputStream())
        assertEquals(300, image.width)
        assertEquals(270, image.height)
        assertEquals(red, image.getRGB(0, 0))
        /** Below the first 256-row band, painted in the second. */
        assertEquals(argb(255, 127, 0, 128), image.getRGB(15, 265))
        doc.close()
    }

    @Test
    fun `a PSD written by another program (ImageMagick) reads back to its layers and composite`() {
        fun resource(name: String) = File(javaClass.classLoader!!.getResource("layers/$name")!!.toURI())
        val doc = PsdReader.read(resource("im_layers.psd"))
        assertEquals(listOf("bg", "l1", "l2"), doc.layers.map { it.name })
        listOf("bg" to "bg.png", "l1" to "l1.png", "l2" to "l2.png").forEach { (name, png) ->
            val node = doc.layers.first { it.name == name } as LayerNode.Pixels
            val image = ImageIO.read(resource(png))
            val pixels = node.pixels!!
            assertEquals(image.width, pixels.bounds.width)
            val out = IntArray(pixels.bounds.width * pixels.bounds.height)
            pixels.readRows(pixels.bounds.top, pixels.bounds.bottom, out)
            for (y in 0 until image.height) for (x in 0 until image.width) {
                assertEquals("$name ($x,$y)", premultiply(image.getRGB(x, y)), out[y * image.width + x])
            }
        }
        assertEquals(Box(10, 5, 40, 25), (doc.layers[1] as LayerNode.Pixels).pixels!!.bounds)

        /** Pillow's alpha_composite of the same PNGs: an independent painter. Rounding may differ by one. */
        val expected = ImageIO.read(resource("comp.png"))
        val mine = paint(doc, Visibility())
        for (y in 0 until doc.height) for (x in 0 until doc.width) {
            val e = expected.getRGB(x, y)
            val m = mine[y * doc.width + x]
            for (shift in listOf(24, 16, 8, 0)) {
                val diff = kotlin.math.abs((e ushr shift and 0xFF) - (m ushr shift and 0xFF))
                assertTrue("($x,$y) channel $shift differs by $diff", diff <= 2)
            }
        }
        doc.close()
    }

    // ---- helpers ------------------------------------------------------------------------------

    private fun paint(doc: LayerDoc, visibility: Visibility): IntArray {
        val surface = Surface(Box(0, 0, doc.width, doc.height))
        Compositor(su.afk.kemonos.browseextract.layers.BandPixels(doc, Box(0, 0, doc.width, doc.height)), visibility).paint(doc.layers, surface)
        return surface.pixels
    }

    private fun open(bytes: ByteArray): LayerDoc {
        val file = File.createTempFile("layers", ".psd").apply { deleteOnExit() }
        file.writeBytes(bytes)
        return PsdReader.read(file)
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun premultiply(p: Int): Int {
        val a = p ushr 24
        if (a == 0) return 0
        if (a == 255) return p
        return argb(a, ((p shr 16 and 0xFF) * a + 127) / 255, ((p shr 8 and 0xFF) * a + 127) / 255, ((p and 0xFF) * a + 127) / 255)
    }

    private fun fill(n: Int, colour: Int) = IntArray(n) { colour }

    class Mask(val left: Int, val top: Int, val right: Int, val bottom: Int, val values: ByteArray, val outside: Int)

    class Spec(
        val name: String,
        val left: Int, val top: Int, val width: Int, val height: Int,
        val pixels: IntArray,
        val hidden: Boolean = false,
        val blend: String = "norm",
        val opacity: Int = 255,
        val clipping: Boolean = false,
        val compression: Int = PsdReader.RLE,
        val mask: Mask? = null,
        val divider: Int = 0,
        val dividerBlend: String? = null,
    )

    private fun layer(
        name: String, left: Int, top: Int, width: Int, height: Int, pixels: IntArray,
        hidden: Boolean = false, blend: String = "norm", opacity: Int = 255, clipping: Boolean = false,
        compression: Int = PsdReader.RLE, mask: Mask? = null,
    ) = Spec(name, left, top, width, height, pixels, hidden, blend, opacity, clipping, compression, mask)

    private fun divider() = Spec("</Layer group>", 0, 0, 0, 0, IntArray(0), divider = 3)

    private fun group(name: String, blend: String, opacity: Int = 255) =
        Spec(name, 0, 0, 0, 0, IntArray(0), blend = if (blend == "pass") "norm" else blend, opacity = opacity, divider = 1, dividerBlend = blend)

    /** A PSD as Photoshop lays it out: header, empty colour data and resources, layers, a raw merged image. */
    private fun psd(width: Int, height: Int, vararg layers: Spec): ByteArray {
        val records = ByteArrayOutputStream()
        val data = ByteArrayOutputStream()
        val r = DataOutputStream(records)
        r.writeShort(layers.size)
        layers.forEach { spec ->
            val channels = listOf(-1 to 24, 0 to 16, 1 to 8, 2 to 0).map { (id, shift) ->
                val plane = ByteArray(spec.width * spec.height) { i -> (spec.pixels[i] ushr shift and 0xFF).toByte() }
                id to channelData(plane, spec.width, spec.height, spec.compression)
            } + listOfNotNull(spec.mask?.let { m -> -2 to channelData(m.values, m.right - m.left, m.bottom - m.top, PsdReader.RAW) })
            r.writeInt(spec.top); r.writeInt(spec.left); r.writeInt(spec.top + spec.height); r.writeInt(spec.left + spec.width)
            r.writeShort(channels.size)
            channels.forEach { (id, bytes) -> r.writeShort(id); r.writeInt(bytes.size) }
            r.write("8BIM".toByteArray()); r.write(spec.blend.toByteArray())
            r.writeByte(spec.opacity); r.writeByte(if (spec.clipping) 1 else 0); r.writeByte(if (spec.hidden) 2 else 0); r.writeByte(0)
            val extra = ByteArrayOutputStream()
            val e = DataOutputStream(extra)
            spec.mask?.let { m ->
                e.writeInt(20); e.writeInt(m.top); e.writeInt(m.left); e.writeInt(m.bottom); e.writeInt(m.right)
                e.writeByte(m.outside); e.writeByte(0); e.writeShort(0)
            } ?: e.writeInt(0)
            e.writeInt(0)
            val ascii = spec.name.filter { it.code < 128 }.toByteArray()
            e.writeByte(ascii.size); e.write(ascii)
            repeat((4 - (1 + ascii.size) % 4) % 4) { e.writeByte(0) }
            val uni = ByteArrayOutputStream()
            DataOutputStream(uni).apply { writeInt(spec.name.length); write(spec.name.toByteArray(Charsets.UTF_16BE)) }
            if (uni.size() % 2 != 0) uni.write(0)
            e.write("8BIMluni".toByteArray()); e.writeInt(uni.size()); e.write(uni.toByteArray())
            if (spec.divider != 0) {
                e.write("8BIMlsct".toByteArray())
                if (spec.dividerBlend != null) {
                    e.writeInt(12); e.writeInt(spec.divider); e.write("8BIM".toByteArray()); e.write(spec.dividerBlend.toByteArray())
                } else {
                    e.writeInt(4); e.writeInt(spec.divider)
                }
            }
            r.writeInt(extra.size()); r.write(extra.toByteArray())
            channels.forEach { (_, bytes) -> data.write(bytes) }
        }
        val info = ByteArrayOutputStream()
        info.write(records.toByteArray()); info.write(data.toByteArray())
        if (info.size() % 2 != 0) info.write(0)

        val out = ByteArrayOutputStream()
        val o = DataOutputStream(out)
        o.write("8BPS".toByteArray()); o.writeShort(1); o.write(ByteArray(6)); o.writeShort(3)
        o.writeInt(height); o.writeInt(width); o.writeShort(8); o.writeShort(3)
        o.writeInt(0); o.writeInt(0)
        o.writeInt(4 + info.size() + 4); o.writeInt(info.size()); o.write(info.toByteArray()); o.writeInt(0)
        o.writeShort(0); o.write(ByteArray(width * height * 3))
        return out.toByteArray()
    }

    private fun channelData(plane: ByteArray, w: Int, h: Int, compression: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.writeShort(compression)
        when (compression) {
            PsdReader.RAW -> d.write(plane)
            PsdReader.RLE -> {
                val rows = (0 until h).map { y -> packBits(plane.copyOfRange(y * w, (y + 1) * w)) }
                rows.forEach { d.writeShort(it.size) }
                rows.forEach { d.write(it) }
            }
            else -> {
                val source = plane.copyOf()
                if (compression == PsdReader.ZIP_PREDICTED) {
                    for (y in 0 until h) for (x in w - 1 downTo 1) source[y * w + x] = (plane[y * w + x] - plane[y * w + x - 1]).toByte()
                }
                val deflater = Deflater()
                deflater.setInput(source); deflater.finish()
                val buffer = ByteArray(source.size + 64)
                val n = deflater.deflate(buffer)
                d.write(buffer, 0, n)
            }
        }
        return out.toByteArray()
    }

    private fun packBits(row: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < row.size) {
            var run = 1
            while (i + run < row.size && run < 128 && row[i + run] == row[i]) run++
            if (run >= 2) {
                out.write(1 - run); out.write(row[i].toInt())
                i += run
            } else {
                var lit = 1
                while (i + lit < row.size && lit < 128 && !(i + lit + 1 < row.size && row[i + lit] == row[i + lit + 1])) lit++
                out.write(lit - 1); out.write(row, i, lit)
                i += lit
            }
        }
        return out.toByteArray()
    }
}
