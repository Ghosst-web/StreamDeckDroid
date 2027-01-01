package io.streamdeckdroid.chat

/** Chat web como la "fuente de navegador" de OBS. [size] es la altura relativa al video. */
data class WebChatConfig(
    val url: String = "",
    val floating: Boolean = false,
    val inStream: Boolean = false,
    val size: Float = 0.6f,
    val textZoom: Int = 100,
    val background: Float = 0f,
    val right: Boolean = false,
    val bottom: Boolean = true,
) {
    val active: Boolean get() = (floating || inStream) && isValidUrl(url)
    val width: Float get() = size * 0.45f
    val x: Float get() = if (right) 0.98f - width else 0.02f
    val y: Float get() = if (bottom) 0.98f - size else 0.02f

    companion object {
        fun isValidUrl(url: String) = url.startsWith("https://") && url.length > 12 && url.none(Char::isWhitespace)
    }
}
