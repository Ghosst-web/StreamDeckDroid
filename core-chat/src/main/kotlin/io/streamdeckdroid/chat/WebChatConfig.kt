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
