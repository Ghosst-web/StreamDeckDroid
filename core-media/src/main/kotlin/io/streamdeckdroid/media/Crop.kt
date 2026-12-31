package io.streamdeckdroid.media

/** Recorte centrado: fracción visible de la textura en cada eje para llenar la capa sin deformar. */
object CenterCrop {
    fun scale(contentAspect: Float, layerAspect: Float): Pair<Float, Float> =
        if (contentAspect > layerAspect) layerAspect / contentAspect to 1f
        else 1f to contentAspect / layerAspect
}
