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
class WebChatOverlay(private val context: Context, private val compositor: SceneCompositor) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var params: WindowManager.LayoutParams? = null
    private var bitmap: Bitmap? = null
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
            compositor.setOverlayImage(LAYER, BitmapImage(target))
            handler.postDelayed(this, 200)
        }
    }

    fun apply(next: WebChatConfig) {
        val previous = config
        config = next
        handler.removeCallbacks(copy)
        if (!next.active || !canShow()) return close()

        val width = (next.width * 1280).toInt()
        val height = (next.size * 720).toInt()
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
        if (next.inStream) handler.post(copy) else compositor.setOverlayImage(LAYER, null)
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
            settings.mediaPlaybackRequiresUserGesture = true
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
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 160 }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y }
                MotionEvent.ACTION_MOVE -> {
                    p.x = startX + (e.rawX - downX).toInt()
                    p.y = startY + (e.rawY - downY).toInt()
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
        compositor.setOverlayImage(LAYER, null)
        web?.let { runCatching { windows.removeView(it) }; it.destroy() }
        web = null
        params = null
        bitmap = null
    }

    companion object { const val LAYER = "webchat" }
}
