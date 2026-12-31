package io.streamdeckdroid.media

import kotlin.math.abs

/** Mezcla PCM de 16 bits sin reservar memoria por bloque (el buffer de salida se reutiliza). */
object AudioMixer {
    /** Mezcla [src] sobre [out] con ganancia y saturación. Devuelve el pico 0..1 de la fuente. */
    fun mixInto(out: ShortArray, src: ShortArray, count: Int, gain: Float): Float {
        var peak = 0
        for (i in 0 until count) {
            val s = (src[i] * gain).toInt()
            peak = maxOf(peak, abs(s))
            out[i] = (out[i] + s).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return (peak / 32767f).coerceAtMost(1f)
    }

    /** Puerta de ruido simple: silencia el bloque si su pico no llega al umbral. */
    fun gate(buffer: ShortArray, count: Int, threshold: Int = 300) {
        for (i in 0 until count) if (abs(buffer[i].toInt()) >= threshold) return
        buffer.fill(0, 0, count)
    }
}
