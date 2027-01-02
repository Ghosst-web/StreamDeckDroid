package io.streamdeckdroid.studio

import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.streamdeckdroid.accounts.AccountRepository
import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.chat.BurnInController
import io.streamdeckdroid.chat.ChatAggregatorService
import io.streamdeckdroid.chat.ChatChannel
import io.streamdeckdroid.chat.OverlayStyle
import io.streamdeckdroid.chat.WebChatConfig
import io.streamdeckdroid.chat.WebSlot
import io.streamdeckdroid.media.oriented
import io.streamdeckdroid.media.AudioSettings
import io.streamdeckdroid.media.DefaultScenes
import io.streamdeckdroid.media.Layer
import io.streamdeckdroid.media.LayerKind
import io.streamdeckdroid.media.Preset
import io.streamdeckdroid.media.Scene
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.StreamEngine
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Acciones que necesitan Android (servicio, permisos, superficies). Las implementa :app. */
interface SessionController {
    fun goLive(config: StreamConfig)
    fun stopLive()
    fun setPaused(paused: Boolean)
    /** Calidad que usará "Iniciar" en el botón flotante. */
    fun setStreamConfig(config: StreamConfig)
    val controlsVisible: StateFlow<Boolean>
    fun canOverlay(): Boolean
    /** Devuelve si el botón flotante quedó visible. */
    fun setControls(visible: Boolean): Boolean
    fun requestScreenCapture()
    fun stopScreenCapture()
    val screenActive: StateFlow<Boolean>
    val screenError: StateFlow<String?>
    /** Imagen de la escena "Comenzamos" (content URI). */
    fun setStartImage(uri: String)
    fun switchCamera()
    fun setPreview(surface: Surface?)
    /** Devuelve si la burbuja quedó visible. */
    fun setBubble(visible: Boolean): Boolean
    /** Reconecta los chats según los destinos habilitados. */
    fun refreshChat(destinations: List<Destination>)
    fun setBubbleStyle(style: OverlayStyle)
    /** Devuelve false si falta el permiso de mostrar sobre otras apps. */
    fun setWebOverlay(slot: WebSlot, config: WebChatConfig, askPermission: Boolean): Boolean
    fun reloadWebOverlay(slot: WebSlot)
    fun loadPrefs(): StudioPrefs
    fun savePrefs(prefs: StudioPrefs)
}

/** Ajustes que se conservan entre sesiones. Posición de cámara en coordenadas 0..1. */
data class StudioPrefs(
    val overlay: OverlayStyle = OverlayStyle(),
    val burnIn: Boolean = false,
    val cameraX: Float = 0.73f,
    val cameraY: Float = 0.73f,
    val cameraSize: Float = 0.25f,
    val kickChatroom: String = "",
    val channels: List<ChatChannel> = emptyList(),
    val youTubeKey: String = "",
    val web: WebChatConfig = WebChatConfig(),
    val alerts: WebChatConfig = WebChatConfig(size = 0.5f, ratio = 1.4f, center = true, bottom = false),
    /** Formato que se ve en la vista previa. */
    val vertical: Boolean = false,
    val sceneId: String = "cam",
    val audio: AudioSettings = AudioSettings(),
    /** Vacío hasta que el usuario elija calidad; entonces manda sobre la recomendada. */
    val preset: String = "",
    val kbps: Int = 0,
    val bubble: Boolean = false,
    /** Lo guarda quien gestiona el botón flotante; savePrefs no lo escribe. */
    val controls: Boolean = false,
) {
    fun web(slot: WebSlot) = if (slot == WebSlot.CHAT) web else alerts
}

data class StudioUiState(
    val prefs: StudioPrefs = StudioPrefs(),
    val scene: Scene = DefaultScenes.all.first(),
    val audio: AudioSettings = AudioSettings(),
    val preset: Preset = Preset.P720_30,
    val kbps: Int = Preset.P720_30.config.videoKbps,
    val chatOpen: Boolean = true,
    val bubble: Boolean = false,
    val notice: String? = null,
)

@HiltViewModel
class StudioViewModel @Inject constructor(
    private val engine: StreamEngine,
    private val accounts: AccountRepository,
    private val chat: ChatAggregatorService,
    private val burnIn: BurnInController,
    private val session: SessionController,
) : ViewModel() {
    private val _ui = MutableStateFlow(StudioUiState())
    val ui = _ui.asStateFlow()
    val engineStatus = engine.status
    val targets = engine.targets
    val levels = engine.audioLevels
    val destinations = accounts.destinations
    val messages = chat.messages
    val chatStatus = chat.status
    val screenActive = session.screenActive
    val screenError = session.screenError
    val controlsVisible = session.controlsVisible

    init {
        val saved = session.loadPrefs()
        val preset = Preset.entries.firstOrNull { it.name == saved.preset } ?: _ui.value.preset
        _ui.update {
            it.copy(
                prefs = saved,
                scene = DefaultScenes.all.firstOrNull { s -> s.id == saved.sceneId } ?: it.scene,
                audio = saved.audio,
                preset = preset,
                kbps = if (saved.kbps > 0) saved.kbps else preset.config.videoKbps,
            )
        }
        engine.updateAudio(saved.audio)
        session.setStreamConfig(preset.config.copy(videoKbps = _ui.value.kbps))
        if (session.canOverlay()) {
            if (saved.bubble) setBubble(true)
            if (saved.controls) session.setControls(true)
        }
        burnIn.setStyle(saved.overlay)
        burnIn.setEnabled(saved.burnIn)
        session.setBubbleStyle(saved.overlay)
        WebSlot.entries.forEach { session.setWebOverlay(it, saved.web(it), askPermission = false) }
        applyScene()
        // Al empezar la captura se cambia a una escena que la muestre; si no, parece que no funciona.
        viewModelScope.launch {
            session.screenActive.collect { active ->
                if (active && _ui.value.scene.layers.none { it.kind == LayerKind.SCREEN }) {
                    selectScene(DefaultScenes.all.first { it.id == "screen" })
                }
            }
        }
        viewModelScope.launch {
            accounts.load()
            // El chat lee todas las cuentas, aunque hayas dejado de transmitir a alguna.
            accounts.destinations.collect { session.refreshChat(it) }
        }
    }

    fun selectScene(scene: Scene) {
        _ui.update { it.copy(scene = scene) }
        updatePrefs { it.copy(sceneId = scene.id) }
        applyScene()
    }

    /** La misma escena se compone dos veces: 16:9 y 9:16. */
    private fun applyScene() {
        val state = _ui.value
        engine.selectScene(compose(state, vertical = false).copy(portrait = compose(state, vertical = true)))
    }

    private fun compose(state: StudioUiState, vertical: Boolean): Scene {
        val p = state.prefs
        val webLayers = WebSlot.entries.map { slot ->
            val box = p.web(slot).box(vertical)
            Layer(slot.layerId, LayerKind.IMAGE, x = box.x, y = box.y, width = box.width, height = box.height)
        }
        val scene = state.scene.oriented(vertical)
        return scene.copy(
            layers = scene.layers.map {
                if (it.kind == LayerKind.CAMERA && it.width < 1f) {
                    it.copy(x = p.cameraX, y = p.cameraY, width = p.cameraSize, height = p.cameraSize)
                } else it
            } + webLayers, // encima de todo; no dibujan nada si están apagadas
        )
    }

    private fun updatePrefs(change: (StudioPrefs) -> StudioPrefs) {
        _ui.update { it.copy(prefs = change(it.prefs)) }
        session.savePrefs(_ui.value.prefs)
    }

    /** Desplaza la cámara pequeña; dx/dy son fracciones de la imagen. */
    fun moveCamera(dx: Float, dy: Float) {
        updatePrefs {
            it.copy(
                cameraX = (it.cameraX + dx).coerceIn(0f, 1f - it.cameraSize),
                cameraY = (it.cameraY + dy).coerceIn(0f, 1f - it.cameraSize),
            )
        }
        applyScene()
    }

    fun setCameraSize(size: Float) {
        updatePrefs {
            it.copy(cameraSize = size, cameraX = it.cameraX.coerceAtMost(1f - size), cameraY = it.cameraY.coerceAtMost(1f - size))
        }
        applyScene()
    }

    fun setKickChatroom(id: String) = updatePrefs { it.copy(kickChatroom = id.filter(Char::isDigit)) }

    fun setWebOverlay(slot: WebSlot, config: WebChatConfig) {
        val allowed = session.setWebOverlay(slot, config, askPermission = config.active)
        // Sin permiso se conserva el enlace y los ajustes, con el cuadro apagado.
        val stored = if (allowed) config else config.copy(floating = false, inStream = false)
        updatePrefs { if (slot == WebSlot.CHAT) it.copy(web = stored) else it.copy(alerts = stored) }
        applyScene()
    }

    fun reloadWebOverlay(slot: WebSlot) = session.reloadWebOverlay(slot)

    /** Solo cambia lo que se ve en la vista previa; cada cuenta tiene su propio formato. */
    fun setVertical(vertical: Boolean) = updatePrefs { it.copy(vertical = vertical) }

    fun setDestinationVertical(d: Destination, vertical: Boolean) = viewModelScope.launch {
        accounts.save(d.copy(vertical = vertical))
    }

    fun addChannel(channel: ChatChannel) {
        updatePrefs { p -> p.copy(channels = p.channels.filterNot { it.key == channel.key } + channel) }
        reconnectChat()
    }

    fun removeChannel(channel: ChatChannel) {
        updatePrefs { p -> p.copy(channels = p.channels - channel) }
        reconnectChat()
    }

    fun setYouTubeKey(key: String) = updatePrefs { it.copy(youTubeKey = key.trim()) }

    /** Vuelve a conectar los chats (tras cambiar canales o claves). */
    fun reconnectChat() = session.refreshChat(accounts.destinations.value)

    fun updateAudio(audio: AudioSettings) {
        engine.updateAudio(audio)
        _ui.update { it.copy(audio = audio) }
        updatePrefs { it.copy(audio = audio) }
    }

    fun selectPreset(preset: Preset, kbps: Int = preset.config.videoKbps) {
        _ui.update { it.copy(preset = preset, kbps = kbps) }
        session.setStreamConfig(preset.config.copy(videoKbps = kbps))
        updatePrefs { it.copy(preset = preset.name, kbps = kbps) }
    }

    /** Calidad recomendada al empezar: solo si el usuario no ha elegido una. */
    fun suggestPreset(preset: Preset, kbps: Int) {
        if (_ui.value.prefs.preset.isNotEmpty()) return
        _ui.update { it.copy(preset = preset, kbps = kbps) }
        session.setStreamConfig(preset.config.copy(videoKbps = kbps))
    }

    fun setPaused(paused: Boolean) = session.setPaused(paused)
    fun setControls(visible: Boolean) { session.setControls(visible) }
    fun toggleChat() = _ui.update { it.copy(chatOpen = !it.chatOpen) }

    fun setBurnIn(enabled: Boolean) {
        burnIn.setEnabled(enabled)
        updatePrefs { it.copy(burnIn = enabled) }
    }

    fun setOverlayStyle(style: OverlayStyle) {
        burnIn.setStyle(style)
        session.setBubbleStyle(style)
        updatePrefs { it.copy(overlay = style) }
    }

    fun setBubble(visible: Boolean) {
        val shown = session.setBubble(visible)
        _ui.update { it.copy(bubble = shown) }
        updatePrefs { it.copy(bubble = shown) }
    }

    fun toggleDestination(d: Destination) = viewModelScope.launch {
        accounts.setEnabled(d.id, !d.enabled)
        engine.setTargetActive(d.copy(enabled = !d.enabled), !d.enabled)
    }

    fun toggleLive(live: Boolean) = if (live) session.stopLive() else session.goLive(_ui.value.preset.config.copy(videoKbps = _ui.value.kbps))

    fun requestScreen() = session.requestScreenCapture()
    fun stopScreen() = session.stopScreenCapture()
    fun setStartImage(uri: String) = session.setStartImage(uri)
    fun switchCamera() = session.switchCamera()
    fun setPreview(surface: Surface?) = session.setPreview(surface)
}
