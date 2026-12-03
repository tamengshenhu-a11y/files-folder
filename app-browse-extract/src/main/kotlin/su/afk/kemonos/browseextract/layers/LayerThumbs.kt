package su.afk.kemonos.browseextract.layers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Small pictures of PSD and CLIP files for the Edit list: the picture the
 * drawing program saved in the file (merged image, CLIP's canvas preview),
 * shrunk. Made once per file version and kept on disk; a few at a time.
 */
object LayerThumbs {
    private const val SIZE = 192
    private val memory = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val gate = Semaphore(2)

    suspend fun load(context: Context, file: File): Bitmap? {
        val key = "v2|${file.absolutePath}|${file.length()}|${file.lastModified()}"
        memory.get(key)?.let { return it }
        return gate.withPermit {
            withContext(Dispatchers.IO) {
                memory.get(key)?.let { return@withContext it }
                val disk = File(File(context.cacheDir, "layer-thumbs").apply { mkdirs() }, sha1(key) + ".png")
                val cached = if (disk.isFile) BitmapFactory.decodeFile(disk.path) else null
                val bitmap = cached ?: runCatching { make(context, file) }.getOrNull()?.also { made ->
                    runCatching { disk.outputStream().use { made.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                }
                bitmap?.also { memory.put(key, it) }
            }
        }
    }

    private fun make(context: Context, file: File): Bitmap? {
        val doc = LayerFiles.open(file, context.cacheDir)
        try {
            val scale = maxOf(1, PreviewPixels.ceilDiv(maxOf(doc.width, doc.height), SIZE))
            doc.merged?.let { merged ->
                val single = LayerDoc(doc.width, doc.height, listOf(LayerNode.Pixels(-1, "", true, 255, Blend.NORMAL, false, pixels = merged)), doc.format, null)
                paint(single, scale)?.let { return it }
            }
            /**
             * No saved picture, or a blank one (Photoshop without "maximize
             * compatibility" leaves it empty): the layers as the file shows them.
             */
            if (doc.limitation != null) return null
            return paint(doc, scale)
        } finally {
            doc.close()
        }
    }

    /** [doc] painted small; null when it comes out one flat colour (nothing to see). */
    private fun paint(doc: LayerDoc, scale: Int): Bitmap? {
        val pixels = PreviewPixels(doc, scale)
        val surface = Surface(Box(0, 0, pixels.width, pixels.height))
        Compositor(pixels, Visibility()).paint(doc.layers, surface)
        if (isFlat(surface.pixels)) return null
        return LayerBitmaps.toBitmap(surface)
    }

    internal fun isFlat(pixels: IntArray): Boolean = pixels.isEmpty() || pixels.all { it == pixels[0] }

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** Premultiplied surfaces to Android bitmaps (which take straight colours). */
object LayerBitmaps {
    fun toBitmap(surface: Surface): Bitmap {
        val w = surface.box.width
        val h = surface.box.height
        val straight = IntArray(w * h)
        surface.pixels.forEachIndexed { i, p -> straight[i] = unpremultiply(p) }
        return Bitmap.createBitmap(straight, w, h, Bitmap.Config.ARGB_8888)
    }

    /** A small copy of [surface] fitting [max]×[max], for a layer's mark in the list. */
    fun thumbnail(surface: Surface, max: Int): Bitmap? {
        val w = surface.box.width
        val h = surface.box.height
        if (w <= 0 || h <= 0) return null
        val step = maxOf(1, PreviewPixels.ceilDiv(maxOf(w, h), max))
        val tw = PreviewPixels.ceilDiv(w, step)
        val th = PreviewPixels.ceilDiv(h, step)
        val out = IntArray(tw * th)
        for (ty in 0 until th) for (tx in 0 until tw) {
            out[ty * tw + tx] = unpremultiply(surface.pixels[(ty * step).coerceAtMost(h - 1) * w + (tx * step).coerceAtMost(w - 1)])
        }
        return Bitmap.createBitmap(out, tw, th, Bitmap.Config.ARGB_8888)
    }

    private fun unpremultiply(p: Int): Int {
        val a = p ushr 24
        return when (a) {
            0 -> 0
            255 -> p
            else -> (a shl 24) or
                (minOf(255, ((p shr 16) and 0xFF) * 255 / a) shl 16) or
                (minOf(255, ((p shr 8) and 0xFF) * 255 / a) shl 8) or
                minOf(255, (p and 0xFF) * 255 / a)
        }
    }
}
