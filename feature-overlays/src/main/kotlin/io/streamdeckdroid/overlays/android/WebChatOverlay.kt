package io.streamdeckdroid.overlays.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.webkit.WebViewClient
import io.streamdeckdroid.chat.WebChatConfig
import io.streamdeckdroid.media.SceneCompositor
import io.streamdeckdroid.media.android.BitmapImage

/**
 * Un WebView en una ventana superpuesta: se ve flotando y/o se copia al video.
 * Sigue adjunto (invisible) cuando solo va en el directo, para que la página no se detenga.
 * Usar solo desde el hilo principal.
 */
class WebChatOverlay(
    private val context: Context,
    private val compositor: SceneCompositor,
    private val layerId: String,
    /** Cada cuánto se copia al video; las alertas animadas necesitan ir más rápido. */
    private val frameMs: Long,
    private val startY: Int,
) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var params: WindowManager.LayoutParams? = null
    private var bitmap: Bitmap? = null // donde se dibuja
    private var shown: Bitmap? = null // lo que ya está en el video
    private var config = WebChatConfig()

    fun canShow() = Settings.canDrawOverlays(context)

    private val copy = object : Runnable {
        override fun run() {
            val view = web ?: return
            val target = bitmap ?: return
            if (!config.inStream) return
            synchronized(target) {
                val canvas = Canvas(target)
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                canvas.drawColor(backgroundColor())
                canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
                view.draw(canvas)
            }
            // Subir una textura cuesta; un chat quieto no hace falta volver a subirlo.
            val previous = shown
            if (previous == null || !target.sameAs(previous)) {
                compositor.setOverlayImage(layerId, BitmapImage(target))
                shown = target
                bitmap = previous?.takeIf { it.width == target.width && it.height == target.height }
                    ?: Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
            }
            handler.postDelayed(this, frameMs)
        }
    }

    fun apply(next: WebChatConfig) {
        val previous = config
        config = next
        handler.removeCallbacks(copy)
        if (!next.active || !canShow()) return close()

        // El mismo dibujo sirve para los dos formatos; cada escena lo coloca a su medida.
        val box = next.box(vertical = false)
        val width = (box.width * 1280).toInt()
        val height = (box.height * 720).toInt()
        val view = web ?: create(width, height)
        view.settings.textZoom = next.textZoom
        view.setBackgroundColor(backgroundColor())
        if (previous.url != next.url || view.url == null) view.loadUrl(next.url)

        val p = params!!
        p.width = width
        p.height = height
        p.alpha = if (next.floating) 1f else 0f
        p.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            if (next.floating) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        windows.updateViewLayout(view, p)

        if (bitmap?.width != width || bitmap?.height != height) {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
        shown = null
        if (next.inStream) handler.post(copy) else compositor.setOverlayImage(layerId, null)
    }

    fun reload() { web?.reload() }

    private fun backgroundColor() = (config.background.coerceIn(0f, 1f) * 255).toInt() shl 24

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun create(width: Int, height: Int): WebView {
        val view = WebView(context).apply {
            settings.javaScriptEnabled = true // los widgets de chat lo necesitan
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mediaPlaybackRequiresUserGesture = false // las alertas suenan solas
            setInitialScale(100)
            setLayerType(View.LAYER_TYPE_SOFTWARE, null) // permite copiarlo a un bitmap
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    // Igual que el CSS por defecto de OBS: fondo transparente.
                    view.evaluateJavascript(
                        "document.documentElement.style.background='transparent';document.body.style.background='transparent';",
                        null,
                    )
                }
            }
        }
        val p = WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = this@WebChatOverlay.startY }
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; originX = p.x; originY = p.y }
                MotionEvent.ACTION_MOVE -> {
                    p.x = originX + (e.rawX - downX).toInt()
                    p.y = originY + (e.rawY - downY).toInt()
                    windows.updateViewLayout(v, p)
                }
            }
            true // arrastrar mueve la ventana
        }
        windows.addView(view, p)
        web = view
        params = p
        return view
    }

    private fun close() {
        compositor.setOverlayImage(layerId, null)
        web?.let { runCatching { windows.removeView(it) }; it.destroy() }
        web = null
        params = null
        bitmap = null
        shown = null
    }
}
