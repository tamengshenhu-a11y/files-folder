package su.afk.kemonos.vault.store

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import su.afk.kemonos.vault.files.FormatFamily
import su.afk.kemonos.vault.files.extensionOf
import su.afk.kemonos.vault.layers.LayerFiles
import su.afk.kemonos.vault.layers.LayerThumbs
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/**
 * The small picture stored inside each encrypted file (in its encrypted
 * head), so lists and tiles show it after reading a few KB instead of the
 * whole file. Made from the plain file just before it is encrypted.
 */
object Thumbs {
    const val SIZE = 384

    suspend fun of(context: Context, file: File): ByteArray? = runCatching {
        val family = FormatFamily.of(extensionOf(file.name))
        val bitmap = when {
            /** At background priority: decoding is the heaviest CPU work of sending ([DeviceLoad]). */
            family == FormatFamily.IMAGE || family == FormatFamily.GIF -> DeviceLoad.lowPriority { picture(file) }
            family == FormatFamily.VIDEO -> DeviceLoad.lowPriority { frame(file) }
            LayerFiles.isLayeredName(file.name) -> LayerThumbs.load(context, file)?.let { scaled(it, recycle = false) }
            else -> null
        } ?: return null
        DeviceLoad.lowPriority {
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
                bitmap.recycle()
                out.toByteArray()
            }
        }
    }.getOrNull()

    private fun picture(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIZE) sample *= 2
        /**
         * ARGB, not RGB_565: measured (12 MP JPEG) the same CPU time, while
         * 565 banded gradients and made the small picture 18 % larger.
         */
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return scaled(decoded, recycle = true)
    }

    private fun frame(file: File): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            /**
             * Scaled by the decoder (Android 8.1+): a 4K frame is never made
             * whole only to be shrunk to [SIZE].
             */
            val frame = runCatching {
                retriever.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIZE, SIZE)
            }.getOrNull()
                ?: retriever.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime
                ?: return null
            scaled(frame, recycle = true)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun scaled(source: Bitmap, recycle: Boolean): Bitmap {
        val longest = max(source.width, source.height)
        if (longest <= SIZE) return if (recycle) source else source.copy(Bitmap.Config.ARGB_8888, false)
        val ratio = SIZE.toFloat() / longest
        val out = Bitmap.createScaledBitmap(source, max(1, (source.width * ratio).toInt()), max(1, (source.height * ratio).toInt()), true)
        if (recycle && out !== source) source.recycle()
        return out
    }
}
