package su.afk.kemonos.vault.ui

import android.content.Context
import android.os.Build
import androidx.compose.runtime.staticCompositionLocalOf
import coil3.ImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.request.allowHardware
import coil3.video.VideoFrameDecoder

/**
 * Image loader for files on the phone: pictures, GIFs that move, and a frame
 * out of videos for their thumbnails.
 *
 * Separate from Pawchive's loader, which is set up for the network. One per
 * process, so thumbnails stay cached across tab switches and rotation.
 */
object FileImages {
    @Volatile
    private var loader: ImageLoader? = null

    fun get(context: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(context.applicationContext)
            .components {
                add(VideoFrameDecoder.Factory())
                /** Files in the vault: decrypted in memory, never as plain files. */
                add(VaultThumbFetcher.Factory(context.applicationContext), VaultThumb::class)
                add(VaultPictureFetcher.Factory(context.applicationContext), VaultPicture::class)
                add(VaultThumbKeyer(context.applicationContext), VaultThumb::class)
                add(VaultPictureKeyer(context.applicationContext), VaultPicture::class)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) add(AnimatedImageDecoder.Factory())
                else add(GifDecoder.Factory())
            }
            .memoryCache {
                MemoryCache.Builder().maxSizePercent(context.applicationContext, 0.25).build()
            }
            /** Software bitmaps: the zoom viewer scales them, and hardware ones fail on huge images. */
            .allowHardware(false)
            .build()
            .also { loader = it }
    }
}

val LocalFileImageLoader = staticCompositionLocalOf<ImageLoader> { error("FileImages not provided") }
