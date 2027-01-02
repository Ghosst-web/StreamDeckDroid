package io.streamdeckdroid.media

enum class VideoCodec { H264, HEVC }

data class StreamConfig(
    val width: Int,
    val height: Int,
    val fps: Int,
    val videoKbps: Int,
    val codec: VideoCodec = VideoCodec.H264,
    val keyframeSeconds: Int = 2,
    val audioKbps: Int = 128,
    val sampleRate: Int = 48_000,
)

enum class Preset(val label: String, val config: StreamConfig) {
    P720_30("720p30", StreamConfig(1280, 720, 30, 3000)),
    P1080_30("1080p30", StreamConfig(1920, 1080, 30, 4500)),
    P1080_60("1080p60", StreamConfig(1920, 1080, 60, 6000)),
}

object PresetSelector {
    /**
     * [uploadKbps] es la subida medida. Con simulcast la subida se multiplica por el número de salidas.
     * Se reserva un 30 % de margen. [capKbps] es el tope más bajo de las plataformas activas.
     */
    fun select(uploadKbps: Int, targets: Int, supports1080p30: Boolean, supports1080p60: Boolean, capKbps: Int = Int.MAX_VALUE): StreamConfig {
        val perTarget = (uploadKbps * 0.7 / targets.coerceAtLeast(1)).toInt()
        val available = minOf(perTarget - 128, capKbps)
        val preset = when {
            supports1080p60 && available >= 6000 -> Preset.P1080_60
            supports1080p30 && available >= 4500 -> Preset.P1080_30
            else -> Preset.P720_30
        }
        return preset.config.copy(videoKbps = preset.config.videoKbps.coerceAtMost(available).coerceAtLeast(800))
    }
}

/** Baja la calidad cuando la subida no da abasto y la recupera poco a poco. */
class NetworkPolicy(private val stepDownMs: Long = 4_000, private val recoveryMs: Long = 30_000) {
    private var level = 0
    private var changedAt: Long? = null

    @Synchronized
    fun update(congested: Boolean, nowMs: Long): Float {
        val since = changedAt?.let { nowMs - it }
        if (congested) {
            if (level < FACTORS.lastIndex && (since == null || since >= stepDownMs)) level++
            changedAt = if (since == null || since >= stepDownMs) nowMs else changedAt
        } else if (level > 0 && since != null && since >= recoveryMs) {
            level--
            changedAt = nowMs
        }
        return FACTORS[level]
    }

    @Synchronized
    fun reset() {
        level = 0
        changedAt = null
    }

    private companion object { val FACTORS = listOf(1f, 0.8f, 0.65f, 0.5f, 0.35f) }
}

/** Niveles iguales a PowerManager.THERMAL_STATUS_* (0..6). */
data class ThermalLimits(val bitrateFactor: Float, val maxFps: Int)

class ThermalPolicy(private val recoveryMs: Long = 60_000) {
    private var level = 0
    private var coolSince: Long? = null

    /** Degrada al instante; recupera un escalón cada [recoveryMs] para no oscilar. */
    @Synchronized
    fun update(status: Int, nowMs: Long): ThermalLimits {
        val wanted = when {
            status >= 4 -> 3 // CRITICAL o peor
            status == 3 -> 2 // SEVERE
            status == 2 -> 1 // MODERATE
            else -> 0
        }
        if (wanted >= level) {
            level = wanted
            coolSince = null
        } else {
            val since = coolSince ?: nowMs.also { coolSince = it }
            if (nowMs - since >= recoveryMs) {
                level--
                coolSince = nowMs
            }
        }
        return LIMITS[level]
    }

    private companion object {
        val LIMITS = listOf(ThermalLimits(1f, 60), ThermalLimits(0.8f, 60), ThermalLimits(0.6f, 30), ThermalLimits(0.4f, 24))
    }
}
