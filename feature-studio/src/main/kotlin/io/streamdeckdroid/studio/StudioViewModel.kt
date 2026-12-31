package io.streamdeckdroid.studio

import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.streamdeckdroid.accounts.AccountRepository
import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.chat.BurnInController
import io.streamdeckdroid.chat.ChatAggregatorService
import io.streamdeckdroid.chat.OverlayStyle
import io.streamdeckdroid.media.AudioSettings
import io.streamdeckdroid.media.DefaultScenes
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
}

data class StudioUiState(
    val scene: Scene = DefaultScenes.all.first(),
    val audio: AudioSettings = AudioSettings(),
    val preset: Preset = Preset.P720_30,
    val kbps: Int = Preset.P720_30.config.videoKbps,
    val chatOpen: Boolean = true,
    val burnIn: Boolean = false,
    val bubble: Boolean = false,
    val overlay: OverlayStyle = OverlayStyle(),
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
    val screenActive = session.screenActive
    val screenError = session.screenError

    init {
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
            accounts.destinations.collect { session.refreshChat(it.filter { d -> d.enabled }) }
        }
    }

    fun selectScene(scene: Scene) {
        engine.selectScene(scene)
        _ui.update { it.copy(scene = scene) }
    }

    fun updateAudio(audio: AudioSettings) {
        engine.updateAudio(audio)
        _ui.update { it.copy(audio = audio) }
    }

    fun selectPreset(preset: Preset, kbps: Int = preset.config.videoKbps) =
        _ui.update { it.copy(preset = preset, kbps = kbps) }
    fun toggleChat() = _ui.update { it.copy(chatOpen = !it.chatOpen) }

    fun setBurnIn(enabled: Boolean) {
        burnIn.setEnabled(enabled)
        _ui.update { it.copy(burnIn = enabled) }
    }

    fun setOverlayStyle(style: OverlayStyle) {
        burnIn.setStyle(style)
        _ui.update { it.copy(overlay = style) }
    }

    fun setBubble(visible: Boolean) {
        val shown = session.setBubble(visible)
        _ui.update { it.copy(bubble = shown) }
    }

    fun toggleDestination(d: Destination) = viewModelScope.launch { accounts.setEnabled(d.id, !d.enabled) }

    fun toggleLive(live: Boolean) = if (live) session.stopLive() else session.goLive(_ui.value.preset.config.copy(videoKbps = _ui.value.kbps))

    fun sendChat(text: String) = viewModelScope.launch {
        val failed = chat.send(text)
        _ui.update { it.copy(notice = if (failed.isEmpty()) null else "No enviado a: ${failed.joinToString { p -> p.label }}") }
    }

    fun requestScreen() = session.requestScreenCapture()
    fun stopScreen() = session.stopScreenCapture()
    fun setStartImage(uri: String) = session.setStartImage(uri)
    fun switchCamera() = session.switchCamera()
    fun setPreview(surface: Surface?) = session.setPreview(surface)
}
