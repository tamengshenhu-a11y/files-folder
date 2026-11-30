package su.afk.kemonos.browseextract.wallpaper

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
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        @Volatile private var frame: Bitmap? = null
        @Volatile private var backdrop: Bitmap? = null
        private var surfaceWidth = 0
        private var surfaceHeight = 0
        private var xOffset = 0.5f
        private var visible = false
        private var tapCount = 0
        private var lastTapAt = 0L


        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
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
            frame?.recycle()
            backdrop?.recycle()
            super.onDestroy()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            if (width != surfaceWidth || height != surfaceHeight) {
                surfaceWidth = width
                surfaceHeight = height
                scope.launch { reload() }
            } else {
                draw()
            }
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            draw()
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            if (isPreview) {
                if (visible) draw()
                return
            }
            val settings = controller.store.data.value.settings
            if (visible) {
                if (settings.changeOnHomeShown) controller.nextFromEvent() else draw()
            } else if (settings.changeOnHomeHidden) {
                /** Changed while hidden, so the new picture is ready when the home screen comes back. */
                controller.nextFromEvent()
            }
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            this.xOffset = xOffset
            if (controller.store.data.value.settings.size == WpSize.SCROLLABLE) draw()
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

        private fun reload() {
            if (surfaceWidth <= 0 || surfaceHeight <= 0) return
            val data = controller.store.data.value
            val settings = data.settings
            val ref = data.current
            val scrollable = settings.size == WpSize.SCROLLABLE
            /** Scrollable: as wide as tall, like the menu's crop for that mode. */
            val targetWidth = if (scrollable) max(surfaceHeight, surfaceWidth) else surfaceWidth
            val targetHeight = surfaceHeight
            val crop = ref?.let { data.crops[it]?.get(settings.size) }
            val loaded = ref?.let { WallpaperBitmaps.load(this@AutoWallpaperService, it, crop, targetWidth, targetHeight, settings) }
            if (ref != null && !isPreview) {
                if (loaded == null) controller.skipUnreadable(ref) else controller.markReadable()
            }
            val oldFrame = frame
            val oldBackdrop = backdrop
            frame = loaded?.first
            backdrop = loaded?.second
            draw()
            if (oldFrame != null && oldFrame !== frame) oldFrame.recycle()
            if (oldBackdrop != null && oldBackdrop !== backdrop) oldBackdrop.recycle()
        }

        @Synchronized
        private fun draw() {
            val holder = surfaceHolder ?: return
            val canvas = runCatching { holder.lockHardwareCanvas() }.getOrNull()
                ?: runCatching { holder.lockCanvas() }.getOrNull() ?: return
            try {
                canvas.drawColor(Color.BLACK)
                val settings = controller.store.data.value.settings
                backdrop?.takeIf { !it.isRecycled }?.let { blur ->
                    canvas.drawBitmap(blur, null, Rect(0, 0, canvas.width, canvas.height), paint)
                }
                frame?.takeIf { !it.isRecycled }?.let { bitmap ->
                    canvas.drawBitmap(bitmap, null, placement(bitmap, canvas, settings), paint)
                }
                if (settings.dim > 0) {
                    canvas.drawColor(Color.argb((settings.dim.coerceIn(0, 100) * 2.55f).roundToInt(), 0, 0, 0))
                }
            } finally {
                runCatching { holder.unlockCanvasAndPost(canvas) }
            }
        }

        /** Where the picture goes: centred; when wider than the screen, moved with the home pages. */
        private fun placement(bitmap: Bitmap, canvas: Canvas, settings: WpSettings): RectF {
            val w = bitmap.width.toFloat()
            val h = bitmap.height.toFloat()
            val left = if (w > canvas.width && settings.size == WpSize.SCROLLABLE) {
                -(w - canvas.width) * xOffset
            } else {
                (canvas.width - w) / 2f
            }
            val top = (canvas.height - h) / 2f
            return RectF(left, top, left + w, top + h)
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
        else File(ref).takeIf { it.isFile }?.inputStream()

    /** Width and height without decoding the pixels; (0, 0) when unreadable. */
    fun size(context: Context, ref: ImageRef): Pair<Int, Int> = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(context, ref)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        bounds.outWidth to bounds.outHeight
    }.getOrDefault(0 to 0)
}
