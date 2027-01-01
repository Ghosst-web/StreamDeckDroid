package io.streamdeckdroid.media

/** Vertical (9:16) para TikTok y similares: se intercambian ancho y alto. */
fun StreamConfig.oriented(vertical: Boolean): StreamConfig =
    if (vertical == height > width) this else copy(width = height, height = width)

/**
 * Las escenas se diseñan en 16:9. En vertical se recolocan chat, imagen y textos para
 * que no salgan estirados; cámara y pantalla llenan su hueco recortando.
 */
fun Scene.oriented(vertical: Boolean): Scene = if (!vertical) this else copy(
    layers = layers.map {
        when {
            it.kind == LayerKind.CHAT -> it.copy(x = 0.02f, y = 0.45f, width = 0.70f, height = 0.39375f)
            it.kind == LayerKind.IMAGE && it.id == "start_image" -> it.copy(x = 0f, y = 0.3418f, width = 1f, height = 0.3164f)
            it.kind == LayerKind.TEXT && it.id == "watermark" -> it.copy(x = 0.60f, y = 0.02f, width = 0.37f, height = 0.039f)
            it.kind == LayerKind.TEXT -> it.copy(x = 0.1f, y = 0.458f, width = 0.8f, height = 0.084f)
            else -> it
        }
    },
)
