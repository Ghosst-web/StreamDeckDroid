package io.streamdeckdroid.chat

/** Las dos "fuentes de navegador": el chat y las alertas (seguidores, donaciones). */
enum class WebSlot(val layerId: String) { CHAT("webchat"), ALERTS("alerts") }

/** Posición y tamaño en fracciones (0..1) del video. */
data class WebBox(val x: Float, val y: Float, val width: Float, val height: Float)

/** Como la "fuente de navegador" de OBS. [size] es la altura relativa al lado corto del video. */
data class WebChatConfig(
    val url: String = "",
    val floating: Boolean = false,
    val inStream: Boolean = false,
    val size: Float = 0.6f,
    val textZoom: Int = 100,
    val background: Float = 0f,
    val right: Boolean = false,
    val bottom: Boolean = true,
    /** Ancho / alto del cuadro en píxeles. */
    val ratio: Float = 0.8f,
    val center: Boolean = false,
    val middle: Boolean = false,
) {
    val active: Boolean get() = (floating || inStream) && isValidUrl(url)
    fun box(vertical: Boolean): WebBox {
        val videoWidth = if (vertical) 720f else 1280f
        val videoHeight = if (vertical) 1280f else 720f
        var h = size * 720f
        var w = h * ratio
        val maxWidth = videoWidth * 0.96f
        if (w > maxWidth) {
            h *= maxWidth / w
            w = maxWidth
        }
        val width = w / videoWidth
        val height = h / videoHeight
        val x = if (center) (1f - width) / 2f else if (right) 0.98f - width else 0.02f
        val y = if (middle) (1f - height) / 2f else if (bottom) 0.98f - height else 0.02f
        return WebBox(x, y, width, height)
    }

    companion object {
        /** https siempre; http (sin cifrar) solo dentro del teléfono o de la red de casa. */
        fun isValidUrl(url: String): Boolean {
            val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            val host = uri.host ?: return false
            return when (uri.scheme?.lowercase()) {
                "https" -> true
                "http" -> isLocal(host.lowercase())
                else -> false
            }
        }

        private val PRIVATE_IP = Regex("(127|10)(\\.\\d{1,3}){3}|192\\.168(\\.\\d{1,3}){2}|172\\.(1[6-9]|2\\d|3[01])(\\.\\d{1,3}){2}")

        private fun isLocal(host: String) = host == "localhost" || host.endsWith(".local") || PRIVATE_IP.matches(host)
    }
}
