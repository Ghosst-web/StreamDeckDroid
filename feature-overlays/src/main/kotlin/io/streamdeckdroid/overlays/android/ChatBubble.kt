package io.streamdeckdroid.overlays.android

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import io.streamdeckdroid.chat.ChatAggregatorService
import io.streamdeckdroid.chat.ChatMessage
import io.streamdeckdroid.chat.OverlayStyle
import io.streamdeckdroid.chat.android.platformIcon
import io.streamdeckdroid.overlays.ChatOverlayModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Burbuja opcional (SYSTEM_ALERT_WINDOW) para leer el chat mientras juegas.
 * Ojo: al capturar pantalla completa, la burbuja TAMBIÉN sale en el directo.
 */
class ChatBubble(private val context: Context, private val scope: CoroutineScope, private val chat: ChatAggregatorService) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var view: TextView? = null
    private var job: Job? = null
    @Volatile private var style = OverlayStyle()

    fun canShow() = Settings.canDrawOverlays(context)

    fun setStyle(style: OverlayStyle) { this.style = style }

    fun show() {
        if (view != null || !canShow()) return
        val params = WindowManager.LayoutParams(
            (260 * context.resources.displayMetrics.density).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 120 }
        val text = TextView(context).apply { setPadding(24, 16, 24, 16) }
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
            val model = ChatOverlayModel()
            var last: Pair<List<ChatMessage>, OverlayStyle>? = null
            while (true) {
                val current = style
                val visible = model.visible(chat.messages.value, current, System.currentTimeMillis())
                if (visible to current != last) {
                    last = visible to current
                    render(text, visible, current)
                }
                delay(400)
            }
        }
    }

    fun hide() {
        job?.cancel()
        view?.let { runCatching { windows.removeView(it) } }
        view = null
    }

    private fun render(view: TextView, messages: List<ChatMessage>, style: OverlayStyle) {
        val base = if (style.darkTheme) 0 else 0xFFFFFF
        val alpha = (style.opacity.coerceIn(0f, 1f) * 255).toInt()
        view.background = GradientDrawable().apply { cornerRadius = 24f; setColor((alpha shl 24) or base) }
        view.setTextColor(if (style.darkTheme) Color.WHITE else Color.BLACK)
        view.setShadowLayer(4f, 0f, 1f, if (style.darkTheme) Color.BLACK else Color.WHITE)
        view.textSize = style.textSize
        val out = SpannableStringBuilder()
        messages.forEach { m ->
            if (out.isNotEmpty()) out.append('\n')
            platformIcon(m.platform)?.let { res ->
                context.getDrawable(res)?.let { icon ->
                    val size = view.lineHeight
                    icon.setBounds(0, 0, size, size)
                    val at = out.length
                    out.append("  ")
                    out.setSpan(ImageSpan(icon), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            val at = out.length
            out.append(m.author)
            out.setSpan(ForegroundColorSpan(0xFFFF8A8A.toInt()), at, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.append("  ").append(m.text.take(120))
        }
        // Sin mensajes queda un punto de agarre para poder moverla.
        view.text = if (out.isEmpty()) "💬" else out
    }
}
