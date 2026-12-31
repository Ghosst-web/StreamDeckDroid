package io.streamdeckdroid.overlays.android

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import io.streamdeckdroid.chat.ChatAggregatorService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Burbuja opcional (SYSTEM_ALERT_WINDOW) para leer el chat mientras juegas.
 * Ojo: al capturar pantalla completa, la burbuja TAMBIÉN sale en el directo.
 */
class ChatBubble(private val context: Context, private val scope: CoroutineScope, private val chat: ChatAggregatorService) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var view: TextView? = null
    private var job: Job? = null

    fun canShow() = Settings.canDrawOverlays(context)

    fun show() {
        if (view != null || !canShow()) return
        val params = WindowManager.LayoutParams(
            (260 * context.resources.displayMetrics.density).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 120 }
        val text = TextView(context).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xB0000000.toInt())
            setPadding(24, 16, 24, 16)
            textSize = 13f
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        text.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - downX).toInt()
                    params.y = startY + (e.rawY - downY).toInt()
                    windows.updateViewLayout(v, params)
                }
                MotionEvent.ACTION_UP -> v.performClick()
            }
            true
        }
        windows.addView(text, params)
        view = text
        job = scope.launch(Dispatchers.Main) {
            chat.messages.collect { list ->
                text.text = list.takeLast(4).joinToString("\n") { "${it.author}: ${it.text.take(80)}" }.ifEmpty { "Chat" }
            }
        }
    }

    fun hide() {
        job?.cancel()
        view?.let { runCatching { windows.removeView(it) } }
        view = null
    }
}
