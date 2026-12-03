package su.afk.kemonos.browseextract

import org.junit.Assert.assertEquals
import org.junit.Test
import su.afk.kemonos.browseextract.layers.BandPixels
import su.afk.kemonos.browseextract.layers.Blend
import su.afk.kemonos.browseextract.layers.Box
import su.afk.kemonos.browseextract.layers.ClipDatabase
import su.afk.kemonos.browseextract.layers.ClipReader
import su.afk.kemonos.browseextract.layers.Compositor
import su.afk.kemonos.browseextract.layers.LayerNode
import su.afk.kemonos.browseextract.layers.Surface
import su.afk.kemonos.browseextract.layers.Visibility
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.Deflater

/**
 * The CLIP reader on a file put together here in the layout CLIP STUDIO
 * uses, with the database answered by a map. It checks the reader's own
 * logic (chunks, tiles, tree, flags); real files are checked on a device.
 */
class ClipLayersTest {

    private class MapDatabase(private val tables: Map<String, List<Map<String, Any?>>>) : ClipDatabase {
        override fun tables() = tables.keys
        override fun rows(table: String) = tables[table].orEmpty()
        override fun close() = Unit
    }

    @Test
    fun `tiles, offsets, order, folders and flags`() {
        val width = 300
        val height = 10
        /** Layer 3 "ink": one red pixel at (1, 1) of its bitmap, and a half-clear one in the second tile. */
        val tileA = colourTile { x, y -> if (x == 1 && y == 1) intArrayOf(255, 255, 0, 0) else null }
        val tileB = colourTile { x, y -> if (x == 0 && y == 0) intArrayOf(128, 0, 0, 255) else null }
        val ext = "extrnlid" + "0".repeat(31) + "1"
        val file = clipFile(mapOf(ext to listOf(tileA, tileB)))

        val attribute = attribute(width = 512, height = 256, columns = 2, rows = 1)
        val db = MapDatabase(
            mapOf(
                "Canvas" to listOf(mapOf("CanvasWidth" to width.toDouble(), "CanvasHeight" to height.toDouble(), "CanvasRootFolder" to 1L)),
                "Layer" to listOf(
                    layer(1, "root", folder = true, firstChild = 2),
                    /** The chain runs top down: "ink" (2) is above "paper" (4); "hidden" (5) is in folder 3. */
                    layer(2, "ink", next = 3, mipmap = 10, offsetX = 2, offsetY = 3, composite = 2),
                    layer(3, "folder", folder = true, firstChild = 5, next = 4, composite = 30),
                    layer(4, "paper", paper = true),
                    layer(5, "hidden", visible = false, clip = true),
                ),
                "Mipmap" to listOf(mapOf("MainId" to 10L, "BaseMipmapInfo" to 20L)),
                "MipmapInfo" to listOf(mapOf("MainId" to 20L, "Offscreen" to 30L)),
                "Offscreen" to listOf(mapOf("MainId" to 30L, "Attribute" to attribute, "BlockData" to ext)),
            ),
        )
        val doc = ClipReader.read(file, File(file.parentFile, "work"), { db }, { null })

        assertEquals(listOf("paper", "folder", "ink"), doc.layers.map { it.name })
        val ink = doc.layers[2] as LayerNode.Pixels
        assertEquals(Blend.MULTIPLY, ink.blend)
        assertEquals(Box(2, 3, 514, 259), ink.pixels!!.bounds)
        val folder = doc.layers[1] as LayerNode.Group
        assertEquals(Blend.PASS_THROUGH, folder.blend)
        assertEquals(false, folder.children.single().visible)
        assertEquals(true, folder.children.single().clipped)

        val rows = IntArray(512 * 2)
        ink.pixels!!.readRows(3, 5, rows)
        assertEquals(0xFFFF0000.toInt(), rows[512 + 1])
        assertEquals("second tile, premultiplied", (128 shl 24) or 128, rows[256])

        /** Multiply red onto white paper is red. */
        val surface = Surface(Box(0, 0, width, height))
        Compositor(BandPixels(doc, Box(0, 0, width, height)), Visibility()).paint(doc.layers, surface)
        assertEquals(0xFFFF0000.toInt(), surface.pixels[4 * width + 3])
        assertEquals(0xFFFFFFFF.toInt(), surface.pixels[0])
        doc.close()
    }

    private fun layer(
        id: Long, name: String, folder: Boolean = false, firstChild: Long = 0, next: Long = 0, mipmap: Long = 0,
        offsetX: Long = 0, offsetY: Long = 0, composite: Long = 0, visible: Boolean = true, clip: Boolean = false, paper: Boolean = false,
    ): Map<String, Any?> = mapOf(
        "MainId" to id, "LayerName" to name, "LayerFolder" to if (folder) 1L else 0L,
        "LayerFirstChildIndex" to firstChild, "LayerNextIndex" to next, "LayerRenderMipmap" to mipmap,
        "LayerOffsetX" to offsetX, "LayerOffsetY" to offsetY, "LayerComposite" to composite,
        "LayerVisibility" to if (visible) 1L else 0L, "LayerClip" to if (clip) 1L else 0L, "LayerOpacity" to 256L,
        "DrawColorEnable" to if (paper) 1L else 0L, "DrawColorMainRed" to 255L, "DrawColorMainGreen" to 255L, "DrawColorMainBlue" to 255L,
    )

    /** An alpha plane, then BGRA, 256×256. [pixel] gives ARGB or null for clear. */
    private fun colourTile(pixel: (Int, Int) -> IntArray?): ByteArray {
        val plane = 256 * 256
        val raw = ByteArray(plane * 5)
        for (y in 0 until 256) for (x in 0 until 256) {
            val p = pixel(x, y) ?: continue
            val i = y * 256 + x
            raw[i] = p[0].toByte()
            raw[plane + i * 4] = p[3].toByte()
            raw[plane + i * 4 + 1] = p[2].toByte()
            raw[plane + i * 4 + 2] = p[1].toByte()
            raw[plane + i * 4 + 3] = 0xFF.toByte()
        }
        return raw
    }

    private fun utf16(text: String): ByteArray = ByteArrayOutputStream().apply {
        DataOutputStream(this).writeInt(text.length)
        write(text.toByteArray(Charsets.UTF_16BE))
    }.toByteArray()

    private fun attribute(width: Int, height: Int, columns: Int, rows: Int): ByteArray = ByteArrayOutputStream().apply {
        val d = DataOutputStream(this)
        d.writeInt(16); d.writeInt(102); d.writeInt(42); d.writeInt(0)
        write(utf16("Parameter"))
        d.writeInt(width); d.writeInt(height); d.writeInt(columns); d.writeInt(rows)
        repeat(16) { d.writeInt(0) }
        write(utf16("InitColor"))
        d.writeInt(0); d.writeInt(0)
    }.toByteArray()

    private fun clipFile(external: Map<String, List<ByteArray?>>): File {
        val body = ByteArrayOutputStream()
        val b = DataOutputStream(body)
        fun chunk(type: String, data: ByteArray) {
            b.write("CHNK$type".toByteArray()); b.writeLong(data.size.toLong()); b.write(data)
        }
        chunk("Head", ByteArray(40))
        external.forEach { (id, tiles) ->
            val blocks = ByteArrayOutputStream()
            val k = DataOutputStream(blocks)
            tiles.forEachIndexed { index, raw ->
                k.writeInt(0)
                k.write(utf16("BlockDataBeginChunk").copyOfRange(4, 4 + 38))
                k.writeInt(index); k.writeInt(raw?.size ?: 0); k.writeInt(256); k.writeInt(256); k.writeInt(if (raw != null) 1 else 0)
                if (raw != null) {
                    val deflater = Deflater()
                    deflater.setInput(raw); deflater.finish()
                    val packed = ByteArray(raw.size + 1024)
                    val n = deflater.deflate(packed)
                    k.writeInt(n + 4); k.write(byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), (n shr 24).toByte())); k.write(packed, 0, n)
                }
                k.writeInt(17); k.write("BlockDataEndChunk".toByteArray(Charsets.UTF_16BE))
            }
            val data = ByteArrayOutputStream()
            DataOutputStream(data).apply { writeLong(id.length.toLong()); write(id.toByteArray()); writeLong(blocks.size().toLong()); write(blocks.toByteArray()) }
            chunk("Exta", data.toByteArray())
        }
        chunk("SQLi", "SQLite format 3\u0000".toByteArray())
        chunk("Foot", ByteArray(0))
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply { write("CSFCHUNK".toByteArray()); writeLong(24L + body.size()); writeLong(24L); write(body.toByteArray()) }
        return File.createTempFile("layers", ".clip").apply {
            deleteOnExit()
            writeBytes(out.toByteArray())
        }
    }
}
