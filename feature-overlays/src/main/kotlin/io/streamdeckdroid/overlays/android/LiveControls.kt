package io.streamdeckdroid.overlays.android

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Botón flotante y translúcido para iniciar, pausar y detener el directo.
 * Cerrado es solo un punto; al tocarlo se despliegan los controles.
 * Ojo: al capturar la pantalla completa, también sale en el directo.
 */
class LiveControls(
    private val context: Context,
    private val onStart: () -> Unit,
    private val onPause: (Boolean) -> Unit,
    private val onStop: () -> Unit,
    private val onHide: () -> Unit,
) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private var root: LinearLayout? = null
    private var live = false
    private var paused = false
    private var open = false
    private var confirmStop = false
    private val close = Runnable { open = false; confirmStop = false; draw() }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START; x = 16; y = 300 }

    fun canShow() = Settings.canDrawOverlays(context)

    fun show() {
        if (root != null || !canShow()) return
        val view = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        windows.addView(view, params)
        root = view
        open = false
        draw()
    }

    fun hide() {
        root?.let { it.removeCallbacks(close); runCatching { windows.removeView(it) } }
        root = null
    }

    fun update(live: Boolean, paused: Boolean) {
        if (live == this.live && paused == this.paused) return
        this.live = live
        this.paused = paused
        confirmStop = false
        draw()
    }

    private fun draw() {
        val view = root ?: return
        view.removeCallbacks(close)
        view.removeAllViews()
        view.background = pill(0x66000000)
        view.alpha = if (open) 0.9f else 0.5f

        val state = when {
            !live -> Color.LTGRAY
            paused -> 0xFFFFC107.toInt()
            else -> 0xFFFF5252.toInt()
        }
        view.addView(button("●", state) { open = !open; confirmStop = false; draw() }.also(::makeDraggable))
        if (!open) return
        if (!live) {
            view.addView(button("▶") { onStart(); close.run() })
        } else {
            view.addView(button(if (paused) "▶" else "❚❚") { onPause(!paused) })
            // Detener pide un segundo toque para no cortar el directo sin querer.
            view.addView(
                button(if (confirmStop) "¿Parar?" else "■", 0xFFFF5252.toInt()) {
                    if (confirmStop) { onStop(); close.run() } else { confirmStop = true; draw() }
                },
            )
        }
        view.addView(button("✕") { hide(); onHide() })
        view.postDelayed(close, 5_000)
    }

    private fun button(label: String, color: Int = Color.WHITE, action: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(color)
        minWidth = (38 * density).toInt()
        setHeight((38 * density).toInt())
        setPadding((6 * density).toInt(), 0, (6 * density).toInt(), 0)
        setOnClickListener { action() }
    }

    private fun pill(color: Int) = GradientDrawable().apply { cornerRadius = 19 * density; setColor(color) }

    private fun makeDraggable(handle: View) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        handle.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (moved || abs(dx) > slop || abs(dy) > slop) {
                        moved = true
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        root?.let { windows.updateViewLayout(it, params) }
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) v.performClick()
            }
            true
        }
    }
}
