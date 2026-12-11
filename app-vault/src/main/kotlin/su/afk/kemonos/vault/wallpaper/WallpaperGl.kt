package su.afk.kemonos.vault.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.SurfaceHolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the wallpaper with OpenGL, on its own thread: stills, GIF frames and
 * video frames alike.
 *
 * Not with a Canvas: a surface once drawn on through a Canvas stays tied to
 * it, and a video player then cannot use it ("setVideoSurfaceTexture failed"),
 * so a folder with pictures and videos could not go from one to the other.
 * Here the player writes into a texture, and every kind of picture gets the
 * same treatment: crop, fill or fit, scrolling with the home pages, dimming.
 */
class WallpaperGl(private val context: Context, private val holder: SurfaceHolder) {

    private val thread = HandlerThread("wallpaper-gl").apply { start() }
    private val gl = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var config: EGLConfig? = null
    private var width = 0
    private var height = 0

    private var plainProgram = 0
    private var videoProgram = 0
    private var solidProgram = 0
    private var pictureTex = 0
    private var backdropTex = 0
    private var videoTex = 0

    /** What is shown, set from the engine; read on the GL thread. */
    private sealed interface Content {
        data class Still(val frame: Bitmap?, val backdrop: Bitmap?) : Content
        data class Animated(val drawable: Drawable, val crop: CropRect?) : Content
        data class Video(val ref: ImageRef, val crop: CropRect?) : Content
    }

    private var content: Content = Content.Still(null, null)
    private var uploadedFrame: Bitmap? = null
    private var uploadedBackdrop: Bitmap? = null
    private var gifCanvasBitmap: Bitmap? = null

    private var player: MediaPlayer? = null
    /** start() or pause() on a player still preparing puts it in its error state: the video would be skipped as unreadable. */
    private var playerPrepared = false
    private var playerTexture: SurfaceTexture? = null
    private var playerSurface: Surface? = null
    private var videoWidth = 0
    private var videoHeight = 0
    private val texMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    @Volatile var settings: WpSettings = WpSettings()
    @Volatile var xOffset: Float = 0.5f
    @Volatile var visible: Boolean = true
        set(value) {
            field = value
            gl.post {
                player?.takeIf { playerPrepared }?.let { p -> runCatching { if (value) p.start() else p.pause() } }
                (animatedDrawable() as? Animatable)?.let { if (value) it.start() else it.stop() }
                if (value) render()
            }
        }

    /** A video the player could not open: the engine goes on to the next file. */
    var onVideoFailed: (ImageRef) -> Unit = {}
    var onVideoReady: () -> Unit = {}

    private val frames = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) {
            gl.post { if (who === animatedDrawable()) render() }
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
            gl.postAtTime(what, `when`)
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            gl.removeCallbacks(what)
        }
    }

    private fun animatedDrawable(): Drawable? = (content as? Content.Animated)?.drawable

    // ---- surface ------------------------------------------------------------------------

    fun surfaceChanged(w: Int, h: Int) = gl.post {
        width = w
        height = h
        if (eglSurface == EGL14.EGL_NO_SURFACE) setUp()
        render()
    }

    fun surfaceDestroyed() {
        /** Waits: the surface must be let go before the system takes it back. */
        val done = java.util.concurrent.CountDownLatch(1)
        gl.post {
            stopVideo()
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, eglSurface)
                eglSurface = EGL14.EGL_NO_SURFACE
            }
            done.countDown()
        }
        done.await(2, java.util.concurrent.TimeUnit.SECONDS)
    }

    fun release() {
        gl.post {
            stopVideo()
            stopAnimated()
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                EGL14.eglTerminate(display)
            }
            display = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
            gifCanvasBitmap?.recycle()
            gifCanvasBitmap = null
            thread.quitSafely()
        }
    }

    private fun setUp() {
        if (display == EGL14.EGL_NO_DISPLAY) {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            EGL14.eglInitialize(display, version, 0, version, 1)
            val attributes = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0)
            config = configs[0]
            eglContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        }
        val surface = holder.surface ?: return
        if (!surface.isValid) return
        eglSurface = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)
        if (plainProgram == 0) {
            plainProgram = program(VERTEX, PLAIN_FRAGMENT)
            videoProgram = program(VERTEX, VIDEO_FRAGMENT)
            solidProgram = program(SOLID_VERTEX, SOLID_FRAGMENT)
            val ids = IntArray(3)
            GLES20.glGenTextures(3, ids, 0)
            pictureTex = ids[0]
            backdropTex = ids[1]
            videoTex = ids[2]
            listOf(pictureTex to GLES20.GL_TEXTURE_2D, backdropTex to GLES20.GL_TEXTURE_2D, videoTex to GLES11Ext.GL_TEXTURE_EXTERNAL_OES).forEach { (id, target) ->
                GLES20.glBindTexture(target, id)
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            }
            uploadedFrame = null
            uploadedBackdrop = null
        }
        /** A video that was playing goes on in the new surface. */
        (content as? Content.Video)?.let { startVideo(it.ref) }
    }

    // ---- what to show ---------------------------------------------------------------------

    fun showStill(frame: Bitmap?, backdrop: Bitmap?) = gl.post {
        stopVideo()
        stopAnimated()
        val old = content as? Content.Still
        content = Content.Still(frame, backdrop)
        render()
        old?.frame?.takeIf { it !== frame }?.recycle()
        old?.backdrop?.takeIf { it !== backdrop }?.recycle()
    }

    fun showAnimated(drawable: Drawable, crop: CropRect?) = gl.post {
        stopVideo()
        stopAnimated()
        recycleStill()
        drawable.callback = frames
        content = Content.Animated(drawable, crop)
        (drawable as? Animatable)?.let { if (visible) it.start() }
        render()
    }

    fun showVideo(ref: ImageRef, crop: CropRect?) = gl.post {
        stopAnimated()
        recycleStill()
        val same = (content as? Content.Video)?.ref == ref && player != null
        content = Content.Video(ref, crop)
        if (!same) {
            stopVideo()
            startVideo(ref)
        }
        render()
    }

    fun redraw() = gl.post { render() }

    private fun recycleStill() {
        val old = content as? Content.Still ?: return
        content = Content.Still(null, null)
        old.frame?.recycle()
        old.backdrop?.recycle()
    }

    private fun stopAnimated() {
        val drawable = animatedDrawable() ?: return
        (drawable as? Animatable)?.stop()
        drawable.callback = null
        content = Content.Still(null, null)
    }

    private fun startVideo(ref: ImageRef) {
        if (eglSurface == EGL14.EGL_NO_SURFACE) return
        val texture = SurfaceTexture(videoTex)
        texture.setOnFrameAvailableListener({ gl.post { render() } }, gl)
        val surface = Surface(texture)
        val mp = MediaPlayer()
        runCatching {
            if (ref.startsWith("content://")) mp.setDataSource(context, Uri.parse(ref)) else mp.setDataSource(ref)
            mp.setSurface(surface)
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnVideoSizeChangedListener { _, w, h ->
                videoWidth = w
                videoHeight = h
            }
            mp.setOnPreparedListener { prepared ->
                if (player !== prepared) return@setOnPreparedListener
                playerPrepared = true
                videoWidth = prepared.videoWidth
                videoHeight = prepared.videoHeight
                if (visible) prepared.start()
                onVideoReady()
            }
            mp.setOnErrorListener { failed, what, extra ->
                android.util.Log.w(TAG, "video failed ($what/$extra): $ref")
                if (player === failed) {
                    stopVideo()
                    onVideoFailed(ref)
                }
                true
            }
            player = mp
            playerPrepared = false
            playerTexture = texture
            playerSurface = surface
            videoWidth = 0
            videoHeight = 0
            mp.prepareAsync()
        }.onFailure {
            android.util.Log.w(TAG, "video not opened: $ref", it)
            mp.release()
            surface.release()
            texture.release()
            onVideoFailed(ref)
        }
    }

    private fun stopVideo() {
        player?.let { mp ->
            runCatching { mp.stop() }
            mp.release()
        }
        player = null
        playerPrepared = false
        playerSurface?.release()
        playerSurface = null
        playerTexture?.release()
        playerTexture = null
    }

    // ---- drawing --------------------------------------------------------------------------

    private fun render() {
        if (eglSurface == EGL14.EGL_NO_SURFACE || width <= 0 || height <= 0) return
        EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        val s = settings
        when (val c = content) {
            is Content.Still -> {
                c.backdrop?.takeIf { !it.isRecycled }?.let { b ->
                    upload(backdropTex, b, uploadedBackdrop)
                    uploadedBackdrop = b
                    quad(plainProgram, GLES20.GL_TEXTURE_2D, backdropTex, 0f, 0f, width.toFloat(), height.toFloat(), CropRect(0f, 0f, 1f, 1f), flip = false)
                }
                c.frame?.takeIf { !it.isRecycled }?.let { f ->
                    upload(pictureTex, f, uploadedFrame)
                    uploadedFrame = f
                    /** Already sized for the screen: centred, or moved with the home pages when wider. */
                    val w = f.width.toFloat()
                    val h = f.height.toFloat()
                    val left = if (w > width && s.size == WpSize.SCROLLABLE) -(w - width) * xOffset else (width - w) / 2f
                    val top = (height - h) / 2f
                    quad(plainProgram, GLES20.GL_TEXTURE_2D, pictureTex, left, top, w, h, CropRect(0f, 0f, 1f, 1f), flip = false)
                }
            }
            is Content.Animated -> {
                val d = c.drawable
                val w = d.intrinsicWidth.coerceAtLeast(1)
                val h = d.intrinsicHeight.coerceAtLeast(1)
                val bitmap = gifCanvasBitmap?.takeIf { it.width == w && it.height == h && !it.isRecycled }
                    ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                        gifCanvasBitmap?.recycle()
                        gifCanvasBitmap = it
                    }
                bitmap.eraseColor(0)
                d.setBounds(0, 0, w, h)
                d.draw(android.graphics.Canvas(bitmap))
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pictureTex)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                uploadedFrame = null
                placeScaled(plainProgram, GLES20.GL_TEXTURE_2D, pictureTex, w, h, c.crop, s, flip = false)
            }
            is Content.Video -> {
                val texture = playerTexture
                if (texture != null && videoWidth > 0 && videoHeight > 0) {
                    runCatching { texture.updateTexImage() }
                    texture.getTransformMatrix(texMatrix)
                    placeScaled(videoProgram, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex, videoWidth, videoHeight, c.crop, s, flip = true)
                    android.opengl.Matrix.setIdentityM(texMatrix, 0)
                }
            }
        }
        if (s.dim > 0) {
            val a = s.dim.coerceIn(0, 100) / 100f
            solid(0f, 0f, 0f, a)
        }
        EGL14.eglSwapBuffers(display, eglSurface)
    }

    /** A picture of [w]×[h] with its chosen part filling or fitting the screen, like the stills. */
    private fun placeScaled(program: Int, target: Int, tex: Int, w: Int, h: Int, crop: CropRect?, s: WpSettings, flip: Boolean) {
        val area = crop ?: CropRect(0f, 0f, 1f, 1f)
        val cw = w * area.width
        val ch = h * area.height
        val scrollable = s.size == WpSize.SCROLLABLE
        val targetW = if (scrollable) max(width, height).toFloat() else width.toFloat()
        val targetH = height.toFloat()
        val scale = if (s.scale == WpScale.FILL) max(targetW / cw, targetH / ch) else min(targetW / cw, targetH / ch)
        val shownW = cw * scale
        val shownH = ch * scale
        val left = if (shownW > width && scrollable) -(shownW - width) * xOffset else (width - shownW) / 2f
        val top = (height - shownH) / 2f
        quad(program, target, tex, left, top, shownW, shownH, area, flip)
    }

    private fun upload(tex: Int, bitmap: Bitmap, uploaded: Bitmap?) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        if (uploaded !== bitmap) GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
    }

    /**
     * A textured rectangle at [left],[top] (pixels, from the top left),
     * showing part [area] of the texture. [flip]: the texture's rows go
     * bottom up (a video texture).
     */
    private fun quad(program: Int, target: Int, tex: Int, left: Float, top: Float, w: Float, h: Float, area: CropRect, flip: Boolean) {
        GLES20.glUseProgram(program)
        val x0 = left / width * 2 - 1
        val x1 = (left + w) / width * 2 - 1
        val y0 = 1 - top / height * 2
        val y1 = 1 - (top + h) / height * 2
        val t0 = if (flip) 1 - area.top else area.top
        val t1 = if (flip) 1 - area.bottom else area.bottom
        val data = floatArrayOf(
            x0, y0, area.left, t0,
            x1, y0, area.right, t0,
            x0, y1, area.left, t1,
            x1, y1, area.right, t1,
        )
        val buffer = floats(data)
        val pos = GLES20.glGetAttribLocation(program, "aPos")
        val uv = GLES20.glGetAttribLocation(program, "aTex")
        buffer.position(0)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, buffer)
        GLES20.glEnableVertexAttribArray(pos)
        buffer.position(2)
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, buffer)
        GLES20.glEnableVertexAttribArray(uv)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTexMatrix"), 1, false, texMatrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, tex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun solid(r: Float, g: Float, b: Float, a: Float) {
        GLES20.glUseProgram(solidProgram)
        val buffer = floats(floatArrayOf(-1f, 1f, 1f, 1f, -1f, -1f, 1f, -1f))
        val pos = GLES20.glGetAttribLocation(solidProgram, "aPos")
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 8, buffer)
        GLES20.glEnableVertexAttribArray(pos)
        /** Premultiplied, like everything else drawn here. */
        GLES20.glUniform4f(GLES20.glGetUniformLocation(solidProgram, "uColor"), r * a, g * a, b * a, a)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun floats(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(values)
            position(0)
        }

    private fun program(vertex: String, fragment: String): Int {
        fun shader(type: Int, code: String): Int = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, code)
            GLES20.glCompileShader(it)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) android.util.Log.w(TAG, "shader: " + GLES20.glGetShaderInfoLog(it))
        }
        return GLES20.glCreateProgram().also { p ->
            GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex))
            GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
            GLES20.glLinkProgram(p)
        }
    }

    private companion object {
        const val TAG = "WallpaperGl"

        const val VERTEX = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;
            }
        """

        const val PLAIN_FRAGMENT = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D uTex;
            void main() { gl_FragColor = texture2D(uTex, vTex); }
        """

        const val VIDEO_FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES uTex;
            void main() { gl_FragColor = texture2D(uTex, vTex); }
        """

        const val SOLID_VERTEX = """
            attribute vec2 aPos;
            void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
        """

        const val SOLID_FRAGMENT = """
            precision mediump float;
            uniform vec4 uColor;
            void main() { gl_FragColor = uColor; }
        """
    }
}
