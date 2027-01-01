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
}

/** Orquesta las piezas. No conoce Android, así que se prueba con dobles. */
class DefaultStreamEngine(
    private val encoder: EncoderPipeline,
    private val compositor: SceneCompositor,
    private val audio: AudioPipeline,
    private val multiTarget: MultiTargetManager,
    private val thermalPolicy: ThermalPolicy = ThermalPolicy(),
) : StreamEngine {
    private val _status = MutableStateFlow(EngineStatus())
    override val status = _status.asStateFlow()
    override val targets = multiTarget.status
    override val audioLevels = audio.levels
    private var lastThermal = 0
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
            val surface = encoder.prepare(config)
            multiTarget.onKeyframeNeeded = encoder::requestKeyframe
            active.forEach { multiTarget.add(it, config) }
            compositor.setFrameRate(config.fps)
            compositor.setEncoderOutput(surface, config)
            encoder.start(multiTarget)
            audio.start(config, multiTarget)
            _status.update { it.copy(state = EngineState.LIVE) }
        } catch (e: Exception) {
            release()
            _status.value = EngineStatus(EngineState.ERROR, error = "No se pudo iniciar (${e.javaClass.simpleName})")
        }
    }

    @Synchronized
    override fun setTargetActive(destination: Destination, active: Boolean) {
        val config = _status.value.config
        if (_status.value.state != EngineState.LIVE || config == null) return
        if (active) multiTarget.add(destination, config) else multiTarget.remove(destination.id)
    }

    @Synchronized
    override fun setPaused(paused: Boolean) {
        if (_status.value.state != EngineState.LIVE || _status.value.paused == paused) return
        _status.update { it.copy(paused = paused) }
        val vertical = _status.value.config?.let { it.height > it.width } == true
        compositor.setScene(if (paused) DefaultScenes.paused.oriented(vertical) else scene)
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
        runCatching { compositor.setEncoderOutput(null, null) }
        runCatching { encoder.stop() }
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
        val current = _status.value
        val config = current.config
        if (current.state != EngineState.LIVE || config == null) {
            _status.update { it.copy(thermalStatus = thermalStatus) }
            return
        }
        val kbps = (config.videoKbps * limits.bitrateFactor).toInt()
        val fps = minOf(config.fps, limits.maxFps)
        if (kbps != current.effectiveKbps) encoder.setVideoBitrate(kbps)
        if (fps != current.effectiveFps) compositor.setFrameRate(fps)
        _status.update { it.copy(effectiveKbps = kbps, effectiveFps = fps, thermalStatus = thermalStatus) }
    }
}
