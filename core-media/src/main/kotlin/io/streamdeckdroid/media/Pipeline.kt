package io.streamdeckdroid.media

import kotlinx.coroutines.flow.StateFlow

enum class TrackType { VIDEO, AUDIO }

/**
 * Muestra codificada. [data] se copia una sola vez al salir del códec y se comparte
 * (solo lectura) entre todos los destinos: 1 codificación, N envíos.
 */
class EncodedPacket(val type: TrackType, val data: ByteArray, val ptsUs: Long, val isKeyframe: Boolean = false)

/** SPS/PPS (y VPS en HEVC) en formato Annex B. */
class VideoFormatInfo(val sps: ByteArray, val pps: ByteArray?, val vps: ByteArray? = null)

interface PacketSink {
    fun onVideoFormat(info: VideoFormatInfo)
    /** No debe bloquear: se llama desde los hilos de los codificadores. */
    fun onPacket(packet: EncodedPacket)
}

/** Superficie de salida opaca (en Android envuelve un Surface). */
interface RenderTarget

/** Imagen para una capa (en Android envuelve un Bitmap). */
interface OverlayImage

interface EncoderPipeline {
    /** Configura el códec y devuelve la superficie donde dibujar (zero-copy GPU -> códec). */
    fun prepare(config: StreamConfig): RenderTarget
    fun start(sink: PacketSink)
    fun setVideoBitrate(kbps: Int)
    fun requestKeyframe()
    fun stop()
}

enum class LayerKind { CAMERA, SCREEN, IMAGE, TEXT, CHAT }

/** Coordenadas normalizadas (0..1) con origen arriba a la izquierda. */
data class Layer(
    val id: String,
    val kind: LayerKind,
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 1f,
    val height: Float = 1f,
    val alpha: Float = 1f,
    val text: String? = null,
)

/** [layers] es la composición 16:9; [portrait] la de 9:16 (si falta, se deduce). */
data class Scene(val id: String, val name: String, val layers: List<Layer>, val portrait: Scene? = null)

object DefaultScenes {
    private val chat = Layer("chat", LayerKind.CHAT, x = 0.02f, y = 0.45f, width = 0.35f, height = 0.53f)
    private val mark = Layer("watermark", LayerKind.TEXT, x = 0.78f, y = 0.02f, width = 0.2f, height = 0.05f, alpha = 0.6f, text = "GUSSTREAM")

    val paused = Scene("paused", "En pausa", listOf(Layer("paused", LayerKind.TEXT, x = 0.2f, y = 0.42f, width = 0.6f, height = 0.14f, text = "En pausa")))

    val all = listOf(
        Scene("cam", "Cámara", listOf(Layer("camera", LayerKind.CAMERA), mark, chat)),
        Scene("game", "Juego + cámara", listOf(Layer("screen", LayerKind.SCREEN), Layer("camera", LayerKind.CAMERA, x = 0.73f, y = 0.73f, width = 0.25f, height = 0.25f), mark, chat)),
        Scene("screen", "Pantalla", listOf(Layer("screen", LayerKind.SCREEN), mark, chat)),
        Scene("start", "Comenzamos", listOf(Layer("start_image", LayerKind.IMAGE), chat.copy(x = 0.75f, y = 0.40f, width = 0.21f, height = 0.41f))),
        Scene("brb", "Vuelvo pronto", listOf(Layer("brb", LayerKind.TEXT, x = 0.2f, y = 0.42f, width = 0.6f, height = 0.14f, text = "Vuelvo pronto"))),
    )
}

/** Todas las llamadas son seguras desde cualquier hilo; la implementación las pasa a su hilo de render. */
interface SceneCompositor {
    fun setScene(scene: Scene)
    /** Hay una salida por formato: horizontal y vertical pueden emitirse a la vez. */
    fun setEncoderOutput(target: RenderTarget?, config: StreamConfig?, vertical: Boolean)
    fun setPreviewOutput(target: RenderTarget?)
    fun setFrameRate(fps: Int)
    fun setOverlayImage(layerId: String, image: OverlayImage?)
    fun release()
}

enum class AudioSourceId { MIC, INTERNAL }

data class AudioSettings(
    val micGain: Float = 1f,
    val internalGain: Float = 0.8f,
    val micMuted: Boolean = false,
    val internalMuted: Boolean = false,
    val noiseSuppression: Boolean = true,
    val monitor: Boolean = false,
)

interface AudioPipeline {
    /** Niveles de pico 0..1 para los vúmetros. */
    val levels: StateFlow<Map<AudioSourceId, Float>>
    fun update(settings: AudioSettings)
    fun start(config: StreamConfig, sink: PacketSink)
    fun stop()
}
