package io.streamdeckdroid.media.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import io.streamdeckdroid.media.CenterCrop
import io.streamdeckdroid.media.DefaultScenes
import io.streamdeckdroid.media.Layer
import io.streamdeckdroid.media.LayerKind
import io.streamdeckdroid.media.OverlayImage
import io.streamdeckdroid.media.RenderTarget
import io.streamdeckdroid.media.Scene
import io.streamdeckdroid.media.SceneCompositor
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.oriented
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val EGL_RECORDABLE_ANDROID = 0x3142

/**
 * Compositor EGL14 + OpenGL ES 2.0. Todo el estado GL vive en el hilo "compositor";
 * los métodos públicos solo publican trabajo en él, así la UI nunca bloquea.
 */
class GlSceneCompositor : SceneCompositor {
    private val thread = HandlerThread("compositor").apply { start() }
    private val gl = Handler(thread.looper)

    private var display = EGL14.EGL_NO_DISPLAY
    private var context = EGL14.EGL_NO_CONTEXT
    private lateinit var eglConfig: EGLConfig
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE

    private class Output(val egl: EGLSurface, val surface: Surface)
    private val encoderOuts = arrayOfNulls<Output>(2) // 0 horizontal, 1 vertical
    private var previewOut: Output? = null

    private class Video(val texture: Int, val surfaceTexture: SurfaceTexture, val surface: Surface) {
        val matrix = FloatArray(16)
        var hasFrame = false
        var rotation = 0
        var aspect = 0f // ancho/alto ya orientado; 0 = no recortar
    }
    private val videos = mutableMapOf<LayerKind, Video>()
    private val images = mutableMapOf<String, Int>() // layerId -> textura 2D
    private val texts = mutableMapOf<String, Pair<String, Int>>()

    private var programOes = 0
    private var program2d = 0
    private val quad = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)).position(0)
    }
    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val flipY = FloatArray(16).also {
        Matrix.setIdentityM(it, 0); Matrix.translateM(it, 0, 0f, 1f, 0f); Matrix.scaleM(it, 0, 1f, -1f, 1f)
    }
    private val scratch = FloatArray(16)

    private var scene: Scene = DefaultScenes.all.first()
    private var frameMs = 33L
    private var released = false

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            val start = SystemClock.uptimeMillis()
            // Una superficie puede desaparecer a mitad de un fotograma; se salta y se sigue.
            runCatching { renderFrame() }.onFailure { Log.w("compositor", "fotograma descartado", it) }
            gl.postAtTime(this, start + frameMs)
        }
    }

    init {
        gl.post { initGl(); tick.run() }
    }

    override fun setScene(scene: Scene) = post { this.scene = scene }

    override fun setFrameRate(fps: Int) = post { frameMs = 1000L / fps.coerceIn(1, 60) }

    override fun setEncoderOutput(target: RenderTarget?, config: StreamConfig?, vertical: Boolean) {
        // Síncrono: al volver, la superficie antigua ya no se usa y el códec puede liberarse.
        val slot = if (vertical) 1 else 0
        runBlockingOnGl { encoderOuts[slot] = replace(encoderOuts[slot], (target as? SurfaceTarget)?.surface) }
    }

    override fun setPreviewOutput(target: RenderTarget?) =
        runBlockingOnGl { previewOut = replace(previewOut, (target as? SurfaceTarget)?.surface) }

    override fun setOverlayImage(layerId: String, image: OverlayImage?) = post {
        val bitmap = (image as? BitmapImage)?.bitmap
        if (bitmap == null) {
            images.remove(layerId)?.let { GLES20.glDeleteTextures(1, intArrayOf(it), 0) }
        } else {
            synchronized(bitmap) { upload(images.getOrPut(layerId) { newTexture(GLES20.GL_TEXTURE_2D) }, bitmap) }
        }
    }

    /** Superficie donde Camera2 o VirtualDisplay deben pintar. */
    fun inputSurface(kind: LayerKind, width: Int, height: Int, onReady: (Surface) -> Unit) = post {
        val video = videos.getOrPut(kind) {
            val tex = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
            val st = SurfaceTexture(tex)
            val v = Video(tex, st, Surface(st))
            st.setOnFrameAvailableListener({ v.hasFrame = true }, gl)
            v
        }
        video.surfaceTexture.setDefaultBufferSize(width, height)
        onReady(video.surface)
    }

    fun setRotation(kind: LayerKind, degrees: Int) = post { videos[kind]?.rotation = degrees }

    fun setContentAspect(kind: LayerKind, aspect: Float) = post { videos[kind]?.aspect = aspect }

    override fun release() {
        gl.post {
            released = true
            gl.removeCallbacks(tick)
            encoderOuts.indices.forEach { encoderOuts[it] = replace(encoderOuts[it], null) }
            previewOut = replace(previewOut, null)
            videos.values.forEach { it.surface.release(); it.surfaceTexture.release() }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, pbuffer)
            EGL14.eglDestroyContext(display, context) // libera texturas y programas
            EGL14.eglReleaseThread()
            thread.quitSafely()
        }
    }

    private fun post(block: () -> Unit) { gl.post { if (!released) block() } }

    private fun runBlockingOnGl(block: () -> Unit) {
        if (Thread.currentThread() == thread) return block()
        val latch = java.util.concurrent.CountDownLatch(1)
        if (gl.post { if (!released) block(); latch.countDown() }) latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun initGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0) { "eglChooseConfig" }
        eglConfig = configs[0]!!
        context = EGL14.eglCreateContext(display, eglConfig, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        pbuffer = EGL14.eglCreatePbufferSurface(display, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
        programOes = program("#extension GL_OES_EGL_image_external : require\n", "samplerExternalOES")
        program2d = program("", "sampler2D")
    }

    private fun replace(old: Output?, surface: Surface?): Output? {
        if (old != null) {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
            EGL14.eglDestroySurface(display, old.egl)
        }
        if (surface == null || !surface.isValid) return null
        val egl = EGL14.eglCreateWindowSurface(display, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
        return if (egl == EGL14.EGL_NO_SURFACE) null else Output(egl, surface)
    }

    private fun renderFrame() {
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
        for (v in videos.values) {
            if (!v.hasFrame) continue
            v.hasFrame = false
            runCatching { v.surfaceTexture.updateTexImage(); v.surfaceTexture.getTransformMatrix(v.matrix) }
        }
        val now = System.nanoTime()
        encoderOuts.forEach { out -> out?.let { draw(it, now) } }
        previewOut?.let { draw(it, now) }
    }

    private fun draw(out: Output, timeNs: Long) {
        if (!EGL14.eglMakeCurrent(display, out.egl, out.egl, context)) return
        val size = IntArray(2)
        EGL14.eglQuerySurface(display, out.egl, EGL14.EGL_WIDTH, size, 0)
        EGL14.eglQuerySurface(display, out.egl, EGL14.EGL_HEIGHT, size, 1)
        GLES20.glViewport(0, 0, size[0], size[1])
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA) // bitmaps premultiplicados
        // Cada salida (y la vista previa) usa la composición que corresponde a su forma.
        val tall = size[1] > size[0]
        val layers = if (tall) (scene.portrait ?: scene.oriented(true)).layers else scene.layers
        layers.forEach { drawLayer(it, size[0], size[1]) }
        EGLExt.eglPresentationTimeANDROID(display, out.egl, timeNs)
        EGL14.eglSwapBuffers(display, out.egl)
    }

    private fun drawLayer(layer: Layer, outW: Int, outH: Int) {
        val w = (layer.width * outW).toInt()
        val h = (layer.height * outH).toInt()
        val left = (layer.x * outW).toInt()
        val bottom = outH - (layer.y * outH).toInt() - h
        GLES20.glViewport(left, bottom, w, h)
        when (layer.kind) {
            LayerKind.SCREEN -> videos[layer.kind]?.let { v -> drawScreen(v, layer, left, bottom, w, h) }
            LayerKind.CAMERA -> videos[layer.kind]?.let { v ->
                // Rotación alrededor del centro antes de aplicar la matriz del SurfaceTexture.
                Matrix.setIdentityM(scratch, 0)
                Matrix.translateM(scratch, 0, 0.5f, 0.5f, 0f)
                Matrix.rotateM(scratch, 0, v.rotation.toFloat(), 0f, 0f, 1f)
                Matrix.translateM(scratch, 0, -0.5f, -0.5f, 0f)
                val m = FloatArray(16).also { Matrix.multiplyMM(it, 0, v.matrix, 0, scratch, 0) }
                if (v.aspect > 0f && h > 0) {
                    val (sx, sy) = CenterCrop.scale(v.aspect, w.toFloat() / h)
                    Matrix.translateM(m, 0, 0.5f, 0.5f, 0f)
                    Matrix.scaleM(m, 0, sx, sy, 1f)
                    Matrix.translateM(m, 0, -0.5f, -0.5f, 0f)
                }
                drawQuad(programOes, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, v.texture, m, layer.alpha)
            }
            LayerKind.TEXT -> drawQuad(program2d, GLES20.GL_TEXTURE_2D, textTexture(layer), flipY, layer.alpha)
            LayerKind.IMAGE, LayerKind.CHAT -> images[layer.id]?.let { drawQuad(program2d, GLES20.GL_TEXTURE_2D, it, flipY, layer.alpha) }
        }
    }

    /**
     * La pantalla se captura en un cuadrado, centrada. Aquí se toma solo la zona con imagen
     * y se ajusta entera dentro de la capa: sin deformar ni recortar, en cualquier formato.
     */
    private fun drawScreen(v: Video, layer: Layer, left: Int, bottom: Int, w: Int, h: Int) {
        val aspect = if (v.aspect > 0f) v.aspect else 1f
        var fitW = w
        var fitH = (w / aspect).toInt()
        if (fitH > h) {
            fitH = h
            fitW = (h * aspect).toInt()
        }
        GLES20.glViewport(left + (w - fitW) / 2, bottom + (h - fitH) / 2, fitW, fitH)
        val m = v.matrix.copyOf()
        Matrix.translateM(m, 0, 0.5f, 0.5f, 0f)
        Matrix.scaleM(m, 0, minOf(1f, aspect), minOf(1f, 1f / aspect), 1f)
        Matrix.translateM(m, 0, -0.5f, -0.5f, 0f)
        drawQuad(programOes, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, v.texture, m, layer.alpha)
    }

    private fun textTexture(layer: Layer): Int {
        val text = layer.text.orEmpty()
        texts[layer.id]?.let { (cached, tex) -> if (cached == text) return tex }
        val bitmap = Bitmap.createBitmap(512, 96, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 56f; textAlign = Paint.Align.CENTER; setShadowLayer(6f, 0f, 2f, Color.BLACK) }
        paint.textSize = minOf(56f, 56f * 490f / paint.measureText(text).coerceAtLeast(1f))
        Canvas(bitmap).drawText(text, 256f, 66f, paint)
        val tex = texts[layer.id]?.second ?: newTexture(GLES20.GL_TEXTURE_2D)
        upload(tex, bitmap)
        bitmap.recycle()
        texts[layer.id] = text to tex
        return tex
    }

    private fun drawQuad(program: Int, target: Int, texture: Int, matrix: FloatArray, alpha: Float) {
        GLES20.glUseProgram(program)
        val pos = GLES20.glGetAttribLocation(program, "aPos")
        val uv = GLES20.glGetAttribLocation(program, "aUv")
        quad.position(0); GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, quad)
        quad.position(2); GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glEnableVertexAttribArray(uv)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMatrix"), 1, false, matrix, 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uAlpha"), alpha)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun newTexture(target: Int): Int {
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(target, id[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id[0]
    }

    private fun upload(texture: Int, bitmap: Bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
    }

    private fun program(header: String, sampler: String): Int {
        val vertex = "attribute vec4 aPos; attribute vec4 aUv; uniform mat4 uMatrix; varying vec2 vUv;" +
            "void main(){ gl_Position = aPos; vUv = (uMatrix * aUv).xy; }"
        val fragment = header + "precision mediump float; varying vec2 vUv; uniform $sampler uTex; uniform float uAlpha;" +
            "void main(){ gl_FragColor = texture2D(uTex, vUv) * uAlpha; }"
        val program = GLES20.glCreateProgram()
        listOf(GLES20.GL_VERTEX_SHADER to vertex, GLES20.GL_FRAGMENT_SHADER to fragment).forEach { (type, source) ->
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == GLES20.GL_TRUE) { GLES20.glGetShaderInfoLog(shader) }
            GLES20.glAttachShader(program, shader)
        }
        GLES20.glLinkProgram(program)
        return program
    }
}
