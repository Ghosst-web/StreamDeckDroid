package io.streamdeckdroid.overlays.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.chat.BurnInController
import io.streamdeckdroid.chat.ChatAggregatorService
import io.streamdeckdroid.chat.ChatMessage
import io.streamdeckdroid.chat.OverlayStyle
import io.streamdeckdroid.media.SceneCompositor
import io.streamdeckdroid.media.android.BitmapImage
import io.streamdeckdroid.overlays.ChatOverlayModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Chat incrustado en el directo. Repinta como máximo 4 veces por segundo y solo si algo cambió,
 * reutilizando un único bitmap (sincronizado con la subida a textura).
 */
class ChatOverlayRenderer(
    scope: CoroutineScope,
    private val chat: ChatAggregatorService,
    private val compositor: SceneCompositor,
    private val layerId: String = "chat",
    private val icons: Map<Platform, Bitmap> = emptyMap(),
) : BurnInController {
    private val enabled = MutableStateFlow(false)
    private val style = MutableStateFlow(OverlayStyle())
    private val model = ChatOverlayModel()
    private val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    private val image = BitmapImage(bitmap)

    init {
        scope.launch {
            var last: Pair<List<ChatMessage>, OverlayStyle>? = null
            while (true) {
                val current = style.value
                val visible = if (enabled.value) model.visible(chat.messages.value, current, System.currentTimeMillis()) else emptyList()
                val key = visible to current
                if (key != last) {
                    last = key
                    if (visible.isEmpty()) compositor.setOverlayImage(layerId, null)
                    else {
                        synchronized(bitmap) { draw(visible, current) }
                        compositor.setOverlayImage(layerId, image)
                    }
                }
                delay(250)
            }
        }
    }

    override fun setEnabled(enabled: Boolean) { this.enabled.value = enabled }
    override fun setStyle(style: OverlayStyle) { this.style.value = style }

    private fun draw(messages: List<ChatMessage>, style: OverlayStyle) {
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val alpha = (style.opacity.coerceIn(0f, 1f) * 255).toInt()
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (style.darkTheme) Color.BLACK else Color.WHITE
            this.alpha = alpha
        }
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f; color = if (style.darkTheme) Color.WHITE else Color.BLACK }
        val name = TextPaint(body).apply { isFakeBoldText = true }
        var bottom = HEIGHT.toFloat()
        for (m in messages.asReversed()) { // el más nuevo abajo
            val top = bottom - ROW
            if (top < 0) break
            canvas.drawRoundRect(RectF(0f, top + 4, WIDTH.toFloat(), bottom), 14f, 14f, background)
            val icon = icons[m.platform]
            if (icon != null) canvas.drawBitmap(icon, null, RectF(14f, top + 14, 46f, top + 46), null)
            val start = if (icon != null) 58f else 16f
            name.color = 0xFFFF8A8A.toInt()
            val label = TextUtils.ellipsize(m.author, name, WIDTH - start - 16f, TextUtils.TruncateAt.END)
            canvas.drawText(label, 0, label.length, start, top + 39, name)
            val text = TextUtils.ellipsize(m.text, body, WIDTH - 32f, TextUtils.TruncateAt.END)
            canvas.drawText(text, 0, text.length, 16f, top + 72, body)
            bottom = top
        }
    }

    private companion object {
        const val WIDTH = 512
        const val HEIGHT = 512
        const val ROW = 84f
    }
}
