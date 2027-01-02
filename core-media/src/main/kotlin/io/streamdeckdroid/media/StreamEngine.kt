package io.streamdeckdroid.media

import io.streamdeckdroid.accounts.Destination
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class EngineState { IDLE, STARTING, LIVE, ERROR }

data class EngineStatus(
    val state: EngineState = EngineState.IDLE,
    val config: StreamConfig? = null,
    val effectiveKbps: Int = 0,
    val effectiveFps: Int = 0,
    val thermalStatus: Int = 0,
    val error: String? = null,
    val paused: Boolean = false,
)

interface StreamEngine {
    val status: StateFlow<EngineStatus>
    val targets: StateFlow<Map<String, TargetStatus>>
    val audioLevels: StateFlow<Map<AudioSourceId, Float>>
    fun start(config: StreamConfig, destinations: List<Destination>)
    fun stop()
    /** Mantiene la conexión, pero emite la pantalla de pausa y sin sonido. */
    fun setPaused(paused: Boolean)
    /** Conecta o corta un destino sin detener el resto del directo. */
    fun setTargetActive(destination: Destination, active: Boolean)
    fun selectScene(scene: Scene)
    fun updateAudio(settings: AudioSettings)
    fun onThermalStatus(thermalStatus: Int, nowMs: Long)
    /** Llamar cada pocos segundos en directo para ajustar la calidad a la red. */
    fun onNetworkTick(nowMs: Long)
}

/** Orquesta las piezas. No conoce Android, así que se prueba con dobles. */
class DefaultStreamEngine(
    private val encoder: EncoderPipeline,
    private val compositor: SceneCompositor,
    private val audio: AudioPipeline,
    private val multiTarget: MultiTargetManager,
    private val thermalPolicy: ThermalPolicy = ThermalPolicy(),
    /** Segundo codificador, para el video 9:16. */
    private val verticalEncoder: EncoderPipeline,
    private val onSessionStart: () -> Unit = {},
) : StreamEngine {
    /** Formatos que se están codificando ahora (false = horizontal, true = vertical). */
    private val encoding = mutableSetOf<Boolean>()
    private val _status = MutableStateFlow(EngineStatus())
    override val status = _status.asStateFlow()
    override val targets = multiTarget.status
    override val audioLevels = audio.levels
    private var lastThermal = 0
    private var thermalFactor = 1f
    private val networkPolicy = NetworkPolicy()
    private var networkFactor = 1f
    // Lo que el usuario tiene elegido; se restaura al salir de la pausa.
    private var scene = DefaultScenes.all.first()
    private var audioSettings = AudioSettings()

    @Synchronized
    override fun start(config: StreamConfig, destinations: List<Destination>) {
        if (_status.value.state == EngineState.LIVE || _status.value.state == EngineState.STARTING) return
        val active = destinations.filter { it.enabled }
        if (active.isEmpty()) {
            _status.value = EngineStatus(EngineState.ERROR, error = "Activa al menos un destino")
            return
        }
        _status.value = EngineStatus(EngineState.STARTING, config, config.videoKbps, config.fps, lastThermal)
        try {
            onSessionStart()
            networkPolicy.reset()
            networkFactor = 1f
            thermalFactor = 1f
            multiTarget.onKeyframeNeeded = { vertical -> encoderFor(vertical).requestKeyframe() }
            compositor.setFrameRate(config.fps)
            // Solo se codifican los formatos que alguna cuenta usa.
            active.map { it.vertical }.distinct().forEach { startVideo(it, config) }
            active.forEach { multiTarget.add(it, config.oriented(it.vertical)) }
            audio.start(config, multiTarget)
            _status.update { it.copy(state = EngineState.LIVE) }
        } catch (e: Exception) {
            release()
            _status.value = EngineStatus(EngineState.ERROR, error = "No se pudo iniciar (${e.javaClass.simpleName})")
        }
    }

    private fun encoderFor(vertical: Boolean) = if (vertical) verticalEncoder else encoder

    private fun startVideo(vertical: Boolean, config: StreamConfig) {
        if (vertical in encoding) return
        val video = encoderFor(vertical)
        encoding += vertical // antes de preparar: si falla, release() lo limpia
        val surface = video.prepare(config.oriented(vertical))
        compositor.setEncoderOutput(surface, config.oriented(vertical), vertical)
        video.start(multiTarget.sink(vertical))
    }

    @Synchronized
    override fun setTargetActive(destination: Destination, active: Boolean) {
        val current = _status.value
        val config = current.config
        if (current.state != EngineState.LIVE || config == null) return
        if (!active) return multiTarget.remove(destination.id)
        runCatching {
            if (destination.vertical !in encoding) {
                startVideo(destination.vertical, config)
                // El nuevo codificador respeta el recorte por calor vigente.
                encoderFor(destination.vertical).setVideoBitrate(current.effectiveKbps)
            }
            multiTarget.add(destination, config.oriented(destination.vertical))
        }.onFailure { e ->
            _status.update { it.copy(error = "No se pudo añadir ${destination.name} (${e.javaClass.simpleName})") }
        }
    }

    @Synchronized
    override fun setPaused(paused: Boolean) {
        if (_status.value.state != EngineState.LIVE || _status.value.paused == paused) return
        _status.update { it.copy(paused = paused) }
        compositor.setScene(if (paused) DefaultScenes.paused else scene)
        audio.update(if (paused) silenced(audioSettings) else audioSettings)
    }

    private fun silenced(settings: AudioSettings) = settings.copy(micMuted = true, internalMuted = true, monitor = false)

    @Synchronized
    override fun stop() {
        setPaused(false)
        release()
        _status.value = EngineStatus(thermalStatus = lastThermal)
    }

    private fun release() {
        // Orden: cortar productores antes de cerrar la salida.
        runCatching { audio.stop() }
        encoding.forEach { vertical ->
            runCatching { compositor.setEncoderOutput(null, null, vertical) }
            runCatching { encoderFor(vertical).stop() }
        }
        encoding.clear()
        multiTarget.stopAll()
    }

    @Synchronized
    override fun selectScene(scene: Scene) {
        this.scene = scene
        if (!_status.value.paused) compositor.setScene(scene)
    }

    @Synchronized
    override fun updateAudio(settings: AudioSettings) {
        audioSettings = settings
        audio.update(if (_status.value.paused) silenced(settings) else settings)
    }

    @Synchronized
    override fun onThermalStatus(thermalStatus: Int, nowMs: Long) {
        lastThermal = thermalStatus
        val limits = thermalPolicy.update(thermalStatus, nowMs)
        thermalFactor = limits.bitrateFactor
        val current = _status.value
        val config = current.config
        if (current.state != EngineState.LIVE || config == null) {
            _status.update { it.copy(thermalStatus = thermalStatus) }
            return
        }
        val fps = minOf(config.fps, limits.maxFps)
        if (fps != current.effectiveFps) compositor.setFrameRate(fps)
        _status.update { it.copy(effectiveFps = fps, thermalStatus = thermalStatus) }
        applyBitrate()
    }

    @Synchronized
    override fun onNetworkTick(nowMs: Long) {
        if (_status.value.state != EngineState.LIVE) return
        networkFactor = networkPolicy.update(multiTarget.congested(), nowMs)
        applyBitrate()
    }

    /** Calor y red reducen la misma tasa de bits. */
    private fun applyBitrate() {
        val current = _status.value
        val config = current.config ?: return
        val kbps = (config.videoKbps * thermalFactor * networkFactor).toInt()
        if (kbps == current.effectiveKbps) return
        encoding.forEach { encoderFor(it).setVideoBitrate(kbps) }
        _status.update { it.copy(effectiveKbps = kbps) }
    }
}
