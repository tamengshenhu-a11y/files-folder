package su.afk.kemonos.vault.wallpaper

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The live wallpaper: draws the current picture of the wallpaper menu.
 *
 * A live wallpaper rather than a picture set once: only that way can it dim,
 * scroll with the home pages, change when the home screen shows or hides, and
 * answer taps.
 */
class AutoWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = AutoEngine()

    private inner class AutoEngine : Engine() {
        private val controller = WallpaperController.from(this@AutoWallpaperService)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Pictures, GIFs and videos all go to the screen through OpenGL ([WallpaperGl]). */
        private var renderer: WallpaperGl? = null
        private var surfaceWidth = 0
        private var surfaceHeight = 0
        private var visible = false
        private var tapCount = 0
        private var lastTapAt = 0L

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            renderer = WallpaperGl(this@AutoWallpaperService, surfaceHolder).apply {
                onVideoFailed = { ref -> if (!isPreview) controller.skipUnreadable(ref) }
                onVideoReady = { if (!isPreview) controller.markReadable() }
            }
            /** Unlock and interval live in the controller: once for the app, not once per engine. */
            if (!isPreview) controller.engineStarted()
            /** Redraw whenever the picture, its crop or the look settings change. */
            scope.launch {
                controller.store.data
                    .map { data -> Triple(data.current, data.current?.let { data.crops[it] }, data.settings) }
                    .distinctUntilChanged()
                    .collect { reload() }
            }
        }

        override fun onDestroy() {
            scope.cancel()
            if (!isPreview) controller.engineStopped()
            renderer?.release()
            renderer = null
            super.onDestroy()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            renderer?.surfaceChanged(width, height)
            if (width != surfaceWidth || height != surfaceHeight) {
                surfaceWidth = width
                surfaceHeight = height
                scope.launch { reload() }
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            /** The video player and GL let go of the surface before the system takes it back. */
            renderer?.surfaceDestroyed()
            super.onSurfaceDestroyed(holder)
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            renderer?.redraw()
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            /** Moving pictures stop while nobody sees them: no battery spent on a hidden home screen. */
            renderer?.visible = visible
            if (isPreview) return
            val settings = controller.store.data.value.settings
            if (visible) {
                if (settings.changeOnHomeShown) controller.nextFromEvent()
            } else if (settings.changeOnHomeHidden) {
                /** Changed while hidden, so the new picture is ready when the home screen comes back. */
                controller.nextFromEvent()
            }
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            renderer?.xOffset = xOffset
            if (controller.store.data.value.settings.size == WpSize.SCROLLABLE) renderer?.redraw()
        }

        /** Taps on empty home screen space arrive as commands from the launcher. */
        override fun onCommand(action: String?, x: Int, y: Int, z: Int, extras: Bundle?, resultRequested: Boolean): Bundle? {
            if (action == WallpaperManager.COMMAND_TAP && !isPreview) {
                val now = SystemClock.uptimeMillis()
                tapCount = if (now - lastTapAt < TAP_GAP_MS) tapCount + 1 else 1
                lastTapAt = now
                val settings = controller.store.data.value.settings
                val count = tapCount
                scope.launch {
                    /** Waits a moment: a third tap turns a double tap into a triple one. */
                    kotlinx.coroutines.delay(TAP_GAP_MS)
                    if (tapCount != count) return@launch
                    when {
                        count >= 3 && settings.tripleTapNextSource -> controller.nextSource()
                        count == 2 && settings.doubleTapNext -> controller.next()
                    }
                    tapCount = 0
                }
            }
            return super.onCommand(action, x, y, z, extras, resultRequested)
        }

        // ---- picture ------------------------------------------------------------------------

        private fun kindOf(ref: ImageRef): WpMediaKind? =
            if (ref.startsWith("content://")) WallpaperStore.kindOf(ref, runCatching { contentResolver.getType(Uri.parse(ref)) }.getOrNull())
            else WallpaperStore.kindOf(ref)

        private fun reload() {
            val renderer = renderer ?: return
            if (surfaceWidth <= 0 || surfaceHeight <= 0) return
            val data = controller.store.data.value
            val settings = data.settings
            renderer.settings = settings
            /** Vault pictures are read through this app's own provider, decrypted as they are read. */
            val ref = data.current?.let { su.afk.kemonos.vault.files.VaultDirectory.playable(this@AutoWallpaperService, it) }
            val crop = data.current?.let { data.crops[it]?.get(settings.size) }
            when (ref?.let(::kindOf)) {
                WpMediaKind.VIDEO -> {
                    renderer.showVideo(ref, crop)
                    return
                }
                WpMediaKind.ANIMATED -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    val drawable = runCatching {
                        val source = if (ref.startsWith("content://")) {
                            android.graphics.ImageDecoder.createSource(contentResolver, Uri.parse(ref))
                        } else {
                            android.graphics.ImageDecoder.createSource(File(ref))
                        }
                        android.graphics.ImageDecoder.decodeDrawable(source)
                    }.getOrNull()
                    if (drawable != null) {
                        if (!isPreview) controller.markReadable()
                        renderer.showAnimated(drawable, crop)
                        return
                    }
                    /** Unreadable as an animation: tried as a still below (its first frame). */
                }
                else -> Unit
            }
            val scrollable = settings.size == WpSize.SCROLLABLE
            /** Scrollable: as wide as tall, like the menu's crop for that mode. */
            val targetWidth = if (scrollable) max(surfaceHeight, surfaceWidth) else surfaceWidth
            val targetHeight = surfaceHeight
            val loaded = ref?.let { WallpaperBitmaps.load(this@AutoWallpaperService, it, crop, targetWidth, targetHeight, settings) }
            if (ref != null && !isPreview) {
                if (loaded == null) data.current?.let(controller::skipUnreadable) else controller.markReadable()
            }
            renderer.showStill(loaded?.first, loaded?.second)
        }
    }

    private companion object {
        const val TAP_GAP_MS = 350L
    }
}

/** Decoding for the wallpaper: only as many pixels as the screen needs. */
object WallpaperBitmaps {

    /**
     * @return the picture sized for [targetWidth] x [targetHeight] (fill: covering
     *         it; fit: inside it), and for fit with blur on, a small blurred copy
     *         filling the screen behind it.
     */
    fun load(
        context: Context,
        ref: ImageRef,
        crop: CropRect?,
        targetWidth: Int,
        targetHeight: Int,
        settings: WpSettings,
    ): Pair<Bitmap, Bitmap?>? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(context, ref)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val area = crop ?: CropRect(0f, 0f, 1f, 1f)
        val srcW = bounds.outWidth * area.width
        val srcH = bounds.outHeight * area.height
        var sample = 1
        while (srcW / (sample * 2) >= targetWidth && srcH / (sample * 2) >= targetHeight) sample *= 2
        val decoded = open(context, ref)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val cropped = Rect(
            (decoded.width * area.left).roundToInt(),
            (decoded.height * area.top).roundToInt(),
            (decoded.width * area.right).roundToInt().coerceAtMost(decoded.width),
            (decoded.height * area.bottom).roundToInt().coerceAtMost(decoded.height),
        )
        val cw = cropped.width().coerceAtLeast(1)
        val ch = cropped.height().coerceAtLeast(1)
        val scale = if (settings.scale == WpScale.FILL) {
            max(targetWidth / cw.toFloat(), targetHeight / ch.toFloat())
        } else {
            minOf(targetWidth / cw.toFloat(), targetHeight / ch.toFloat())
        }
        val outW = (cw * scale).roundToInt().coerceAtLeast(1)
        val outH = (ch * scale).roundToInt().coerceAtLeast(1)
        /** Fill keeps only what covers the target: no larger than it, centred. */
        val finalW = if (settings.scale == WpScale.FILL) minOf(outW, targetWidth) else outW
        val finalH = if (settings.scale == WpScale.FILL) minOf(outH, targetHeight) else outH
        val out = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            decoded,
            cropped,
            RectF((finalW - outW) / 2f, (finalH - outH) / 2f, (finalW + outW) / 2f, (finalH + outH) / 2f),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        val blur = if (settings.scale == WpScale.FIT && settings.blurBehindFit) {
            /** A tiny copy stretched over the screen reads as a soft blur, cheaply. */
            val small = Bitmap.createScaledBitmap(decoded, 24, (24f * decoded.height / decoded.width).roundToInt().coerceAtLeast(1), true)
            val mid = Bitmap.createScaledBitmap(small, 96, (96f * small.height / small.width).roundToInt().coerceAtLeast(1), true)
            if (small !== mid) small.recycle()
            mid
        } else {
            null
        }
        decoded.recycle()
        out to blur
    }.getOrNull()

    fun open(context: Context, ref: ImageRef): InputStream? =
        if (ref.startsWith("content://")) context.contentResolver.openInputStream(Uri.parse(ref))
        else if (su.afk.kemonos.vault.files.VaultPaths.isVirtual(ref)) {
            su.afk.kemonos.vault.files.VaultDirectory.contentUri(context, ref)?.let { context.contentResolver.openInputStream(it) }
        } else File(ref).takeIf { it.isFile }?.inputStream()

    /** Width and height without decoding the pixels; (0, 0) when unreadable. */
    fun size(context: Context, ref: ImageRef): Pair<Int, Int> = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(context, ref)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        bounds.outWidth to bounds.outHeight
    }.getOrDefault(0 to 0)
}
