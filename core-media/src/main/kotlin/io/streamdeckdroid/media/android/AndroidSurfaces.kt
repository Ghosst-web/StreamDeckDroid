package io.streamdeckdroid.media.android

import android.graphics.Bitmap
import android.view.Surface
import io.streamdeckdroid.media.OverlayImage
import io.streamdeckdroid.media.RenderTarget
import java.util.concurrent.atomic.AtomicLong

class SurfaceTarget(val surface: Surface) : RenderTarget

/** El bitmap puede reutilizarse: quien dibuja y quien sube la textura sincronizan sobre él. */
class BitmapImage(val bitmap: Bitmap) : OverlayImage

/** Reloj común de audio y vídeo: ambos PTS empiezan en 0 en cada sesión. */
class SessionClock {
    private val baseUs = AtomicLong(0)
    fun reset() = baseUs.set(System.nanoTime() / 1000)
    fun rebase(monotonicUs: Long) = (monotonicUs - baseUs.get()).coerceAtLeast(0)
    fun nowUs() = rebase(System.nanoTime() / 1000)
}
