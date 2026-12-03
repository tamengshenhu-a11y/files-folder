package su.afk.kemonos.browseextract

import org.junit.Assume.assumeTrue
import org.junit.Test
import su.afk.kemonos.browseextract.layers.Blend
import su.afk.kemonos.browseextract.layers.Box
import su.afk.kemonos.browseextract.layers.Compositor
import su.afk.kemonos.browseextract.layers.LayerDoc
import su.afk.kemonos.browseextract.layers.LayerNode
import su.afk.kemonos.browseextract.layers.PreviewPixels
import su.afk.kemonos.browseextract.layers.PsdReader
import su.afk.kemonos.browseextract.layers.Surface
import su.afk.kemonos.browseextract.layers.Visibility
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * Real PSDs against the picture their own program saved in them: run by hand
 * with LAYER_CHECK_DIR=<folder of .psd/.psb>. Skipped otherwise — no artwork
 * is kept with the code. Writes <name>.mine.png and <name>.saved.png next to
 * each file for a look.
 */
class RealLayerFilesCheck {

    @Test
    fun `composite matches the saved picture`() {
        val dir = System.getenv("LAYER_CHECK_DIR")?.let(::File)
        assumeTrue("set LAYER_CHECK_DIR to run", dir != null && dir.isDirectory)
        dir!!.listFiles().orEmpty().filter { it.extension.lowercase() in setOf("psd", "psb") }.sortedBy { it.name }.forEach { file ->
            val started = System.currentTimeMillis()
            val doc = PsdReader.read(file)
            val opened = System.currentTimeMillis() - started
            val scale = maxOf(1, PreviewPixels.ceilDiv(maxOf(doc.width, doc.height), 1024))
            val mine = paint(doc, scale)
            val painted = System.currentTimeMillis() - started - opened
            val saved = doc.merged?.let { merged ->
                paint(LayerDoc(doc.width, doc.height, listOf(LayerNode.Pixels(-1, "m", true, 255, Blend.NORMAL, false, pixels = merged)), doc.format, null), scale)
            }
            val nodes = doc.allNodes()
            val kinds = nodes.groupingBy { it.javaClass.simpleName }.eachCount()
            val blends = nodes.map { it.blend }.groupingBy { it }.eachCount()
            val line = StringBuilder("${file.name}: ${doc.width}x${doc.height} ${kinds} blends=$blends limitation=${doc.limitation} open=${opened}ms paint=${painted}ms")
            if (saved != null) {
                var sum = 0L
                var big = 0
                for (i in mine.pixels.indices) {
                    val d = diff(mine.pixels[i], saved.pixels[i])
                    sum += d
                    if (d > 48) big++
                }
                line.append(" meanDiff=${"%.2f".format(sum.toDouble() / (mine.pixels.size * 3))} far=${"%.2f".format(100.0 * big / mine.pixels.size)}%")
                write(saved, File(file.path + ".saved.png"))
            }
            write(mine, File(file.path + ".mine.png"))
            println(line)
            doc.close()
        }
    }

    private fun paint(doc: LayerDoc, scale: Int): Surface {
        val pixels = PreviewPixels(doc, scale)
        val surface = Surface(Box(0, 0, pixels.width, pixels.height))
        Compositor(pixels, Visibility()).paint(doc.layers, surface)
        return surface
    }

    /** Colour difference over white, as the saved picture is flattened. */
    private fun diff(a: Int, b: Int): Int {
        fun onWhite(p: Int, shift: Int): Int {
            val alpha = p ushr 24
            return (p ushr shift and 0xFF) + (255 - alpha)
        }
        return listOf(16, 8, 0).sumOf { abs(onWhite(a, it) - onWhite(b, it)) }
    }

    private fun write(surface: Surface, out: File) {
        val w = surface.box.width
        val h = surface.box.height
        val image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) for (x in 0 until w) {
            val p = surface.pixels[y * w + x]
            val a = p ushr 24
            fun c(shift: Int) = ((p ushr shift and 0xFF) + (255 - a)).coerceAtMost(255)
            image.setRGB(x, y, (c(16) shl 16) or (c(8) shl 8) or c(0))
        }
        ImageIO.write(image, "png", out)
    }
}
