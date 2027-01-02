package io.streamdeckdroid.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Surface
import android.widget.Toast
import android.Manifest
import android.content.pm.PackageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.chat.ChatAggregatorService
import io.streamdeckdroid.chat.ChatChannel
import io.streamdeckdroid.chat.ChatChannels
import io.streamdeckdroid.chat.ChatConnector
import io.streamdeckdroid.chat.YouTubeChatConnector
import io.streamdeckdroid.chat.android.YouTubeDataApi
import io.streamdeckdroid.chat.KickProtocol
import io.streamdeckdroid.chat.KickPublicChatConnector
import io.streamdeckdroid.chat.OverlayStyle
import io.streamdeckdroid.chat.WebChatConfig
import io.streamdeckdroid.chat.WebSlot
import android.content.SharedPreferences
import io.streamdeckdroid.chat.android.KickChannels
import io.streamdeckdroid.chat.TwitchChatConnector
import io.streamdeckdroid.chat.android.OkHttpLineSocket
import io.streamdeckdroid.media.EngineState
import io.streamdeckdroid.media.AudioSettings
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.StreamEngine
import io.streamdeckdroid.media.android.BitmapImage
import io.streamdeckdroid.media.android.CaptureController
import io.streamdeckdroid.media.android.GlSceneCompositor
import io.streamdeckdroid.media.android.SurfaceTarget
import io.streamdeckdroid.overlays.android.ChatBubble
import io.streamdeckdroid.overlays.android.LiveControls
import io.streamdeckdroid.media.Preset
import io.streamdeckdroid.overlays.android.WebChatOverlay
import io.streamdeckdroid.studio.SessionController
import io.streamdeckdroid.studio.StudioPrefs
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow

@Singleton
class AndroidSessionController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scope: CoroutineScope,
    private val chat: ChatAggregatorService,
    private val compositor: GlSceneCompositor,
    private val capture: CaptureController,
    private val engine: StreamEngine,
) : SessionController {
    /** Peticiones que solo puede atender una Activity. */
    val screenRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val bubble = ChatBubble(context, scope, chat)
    override val screenActive = capture.screenActive
    override val screenError = capture.screenError.asStateFlow()
    private val startFile = File(context.filesDir, "start.jpg")

    private var streamConfig = Preset.P720_30.config
    /** La actualiza MainActivity; sin la app a la vista se suelta la cámara al detener. */
    var appVisible = false
    private val _controlsVisible = MutableStateFlow(false)
    override val controlsVisible = _controlsVisible.asStateFlow()
    private val controls = LiveControls(
        context,
        onStart = {
            context.startActivity(Intent(context, StartLiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },
        onPause = engine::setPaused,
        onStop = {
            stopLive()
            if (!appVisible) capture.stopCamera()
        },
        onHide = {
            _controlsVisible.value = false
            rememberControls(false)
        },
    )

    init {
        loadStartImage()
        if (context.getSharedPreferences("studio", Context.MODE_PRIVATE).getBoolean("camFront", false)) {
            capture.facing = CameraCharacteristics.LENS_FACING_FRONT
        }
        scope.launch(Dispatchers.Main) {
            var previous = engine.status.value.state
            engine.status.collect { status ->
                controls.update(status.state == EngineState.LIVE || status.state == EngineState.STARTING, status.paused)
                // Con el botón flotante no se ve la app: el error se avisa por encima.
                if (status.state == EngineState.ERROR && previous != EngineState.ERROR && !appVisible) {
                    Toast.makeText(context, status.error.orEmpty(), Toast.LENGTH_LONG).show()
                }
                previous = status.state
            }
        }
    }

    override fun setStreamConfig(config: StreamConfig) { streamConfig = config }

    override fun setPaused(paused: Boolean) = engine.setPaused(paused)

    override fun setControls(visible: Boolean): Boolean {
        if (visible && !controls.canShow()) {
            openOverlaySettings()
            return false
        }
        if (visible) controls.show() else controls.hide()
        rememberControls(visible)
        _controlsVisible.value = visible
        return visible
    }

    private fun rememberControls(visible: Boolean) = prefs.edit().putBoolean("controls", visible).apply()

    fun startFromControls() {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) capture.startCamera()
        goLive(streamConfig)
    }

    private var chatKey: List<String>? = null

    override fun goLive(config: StreamConfig) = StreamingService.goLive(context, config)
    override fun stopLive() = StreamingService.stop(context)
    override fun requestScreenCapture() { screenRequests.tryEmit(Unit) }
    override fun switchCamera() {
        capture.switchCamera()
        prefs.edit().putBoolean("camFront", capture.facing == CameraCharacteristics.LENS_FACING_FRONT).apply()
    }

    override fun canOverlay() = Settings.canDrawOverlays(context)

    override fun stopScreenCapture() {
        // En directo solo se suelta la pantalla; fuera de directo se apaga también el servicio.
        if (engine.status.value.state == EngineState.LIVE) capture.stopScreen() else StreamingService.stop(context)
    }

    override fun setStartImage(uri: String) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT < 28) {
                    val old = context.contentResolver.openInputStream(Uri.parse(uri))!!.use { BitmapFactory.decodeStream(it) }
                    startFile.outputStream().use { cropToWide(old).compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    return@runCatching loadStartImage()
                }
                val source = ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))
                val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize((info.size.width / 1920).coerceAtLeast(1))
                }
                startFile.outputStream().use { cropToWide(bitmap).compress(Bitmap.CompressFormat.JPEG, 90, it) }
                loadStartImage()
            }
        }
    }

    private fun loadStartImage() {
        // ImageDecoder requiere API 28; en 26-27 se usa BitmapFactory para la imagen guardada.
        val bitmap = startFile.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
            ?: BitmapFactory.decodeResource(context.resources, R.drawable.scene_start)
        compositor.setOverlayImage("start_image", BitmapImage(bitmap))
    }

    /** Recorte centrado a 16:9 para no deformar la imagen. */
    private fun cropToWide(b: Bitmap): Bitmap {
        val w = minOf(b.width, b.height * 16 / 9)
        val h = minOf(b.height, w * 9 / 16)
        return Bitmap.createBitmap(b, (b.width - w) / 2, (b.height - h) / 2, w, h)
    }

    override fun setPreview(surface: Surface?) {
        compositor.setPreviewOutput(surface?.let(::SurfaceTarget))
    }

    override fun setBubble(visible: Boolean): Boolean {
        if (!visible) {
            bubble.hide()
            return false
        }
        if (!bubble.canShow()) {
            // El permiso se concede en Ajustes; el usuario vuelve y pulsa otra vez.
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return false
        }
        bubble.show()
        return true
    }

    override fun refreshChat(destinations: List<Destination>) {
        val saved = loadPrefs()
        // Canales añadidos a mano primero; las cuentas de emisión de Twitch y Kick se leen solas.
        val accounts = destinations.filter { it.platform == Platform.TWITCH || it.platform == Platform.KICK }
            .map { ChatChannel(it.platform, it.name, if (it.platform == Platform.KICK) saved.kickChatroom else "") }
        val channels = (saved.channels + accounts).distinctBy { it.key }
        val key = channels.map { "${it.key}:${it.roomId}" } + saved.youTubeKey
        if (key == chatKey) return
        chatKey = key
        chat.start(channels.mapNotNull { connector(it, saved.youTubeKey) })
    }

    private fun connector(channel: ChatChannel, youTubeKey: String): ChatConnector? {
        val target = channel.target.trim()
        return when (channel.platform) {
            Platform.TWITCH -> TwitchChatConnector(OkHttpLineSocket(), target)
            Platform.KICK -> KickPublicChatConnector(OkHttpLineSocket(KickProtocol.URL), "Kick $target") {
                channel.roomId.toLongOrNull() ?: KickChannels.chatroomId(target)
            }
            Platform.YOUTUBE -> ChatChannels.youTubeVideoId(target)?.takeIf { youTubeKey.isNotEmpty() }?.let { video ->
                val api = YouTubeDataApi(youTubeKey)
                YouTubeChatConnector(api, "YouTube") { api.liveChatId(video) }
            }
            Platform.TIKTOK, Platform.GENERIC -> null
        }
    }

    private val webOverlays = mapOf(
        WebSlot.CHAT to WebChatOverlay(context, compositor, WebSlot.CHAT.layerId, frameMs = 200, startY = 160),
        WebSlot.ALERTS to WebChatOverlay(context, compositor, WebSlot.ALERTS.layerId, frameMs = 100, startY = 520),
    )
    override fun setWebOverlay(slot: WebSlot, config: WebChatConfig, askPermission: Boolean): Boolean {
        val overlay = webOverlays.getValue(slot)
        if (config.active && !overlay.canShow()) {
            if (askPermission) openOverlaySettings()
            return false
        }
        overlay.apply(config)
        return true
    }

    override fun reloadWebOverlay(slot: WebSlot) = webOverlays.getValue(slot).reload()

    private fun openOverlaySettings() {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun setBubbleStyle(style: OverlayStyle) = bubble.setStyle(style)

    private val prefs = context.getSharedPreferences("studio", Context.MODE_PRIVATE)

    override fun loadPrefs(): StudioPrefs {
        val d = StudioPrefs()
        val o = d.overlay
        val settings = context.getSharedPreferences("studio", Context.MODE_PRIVATE)
        return StudioPrefs(
            overlay = o.copy(
                opacity = settings.getFloat("opacity", o.opacity),
                textSize = settings.getFloat("textSize", o.textSize),
                autoHideMs = settings.getLong("autoHide", o.autoHideMs),
                darkTheme = settings.getBoolean("dark", o.darkTheme),
            ),
            burnIn = settings.getBoolean("burnIn", d.burnIn),
            cameraX = settings.getFloat("camX", d.cameraX),
            cameraY = settings.getFloat("camY", d.cameraY),
            cameraSize = settings.getFloat("camSize", d.cameraSize),
            kickChatroom = settings.getString("kickRoom", "").orEmpty(),
            channels = ChatChannels.decode(settings.getString("channels", "").orEmpty()),
            youTubeKey = settings.getString("ytKey", "").orEmpty(),
            web = readWeb(settings, "web", d.web),
            alerts = readWeb(settings, "alert", d.alerts),
            vertical = settings.getBoolean("vertical", d.vertical),
            sceneId = settings.getString("scene", d.sceneId).orEmpty(),
            audio = AudioSettings(
                micGain = settings.getFloat("micGain", d.audio.micGain),
                internalGain = settings.getFloat("internalGain", d.audio.internalGain),
                micMuted = settings.getBoolean("micMuted", d.audio.micMuted),
                internalMuted = settings.getBoolean("internalMuted", d.audio.internalMuted),
                noiseSuppression = settings.getBoolean("noise", d.audio.noiseSuppression),
                monitor = settings.getBoolean("monitor", d.audio.monitor),
            ),
            preset = settings.getString("preset", d.preset).orEmpty(),
            kbps = settings.getInt("videoKbps", d.kbps),
            bubble = settings.getBoolean("bubble", d.bubble),
            controls = settings.getBoolean("controls", d.controls),
        )
    }

    override fun savePrefs(prefs: StudioPrefs) {
        this.prefs.edit()
            .putFloat("opacity", prefs.overlay.opacity).putFloat("textSize", prefs.overlay.textSize)
            .putLong("autoHide", prefs.overlay.autoHideMs).putBoolean("dark", prefs.overlay.darkTheme)
            .putBoolean("burnIn", prefs.burnIn).putFloat("camX", prefs.cameraX).putFloat("camY", prefs.cameraY)
            .putFloat("camSize", prefs.cameraSize).putString("kickRoom", prefs.kickChatroom)
            .putString("channels", ChatChannels.encode(prefs.channels)).putString("ytKey", prefs.youTubeKey)
            .putWeb("web", prefs.web).putWeb("alert", prefs.alerts).putBoolean("vertical", prefs.vertical)
            .putString("scene", prefs.sceneId).putString("preset", prefs.preset).putInt("videoKbps", prefs.kbps)
            .putFloat("micGain", prefs.audio.micGain).putFloat("internalGain", prefs.audio.internalGain)
            .putBoolean("micMuted", prefs.audio.micMuted).putBoolean("internalMuted", prefs.audio.internalMuted)
            .putBoolean("noise", prefs.audio.noiseSuppression).putBoolean("monitor", prefs.audio.monitor)
            .putBoolean("bubble", prefs.bubble)
            .apply()
    }

    private fun readWeb(s: SharedPreferences, key: String, d: WebChatConfig) = d.copy(
        url = s.getString("${key}Url", d.url).orEmpty(),
        floating = s.getBoolean("${key}Floating", d.floating),
        inStream = s.getBoolean("${key}Stream", d.inStream),
        size = s.getFloat("${key}Size", d.size),
        textZoom = s.getInt("${key}Zoom", d.textZoom),
        background = s.getFloat("${key}Bg", d.background),
        right = s.getBoolean("${key}Right", d.right),
        bottom = s.getBoolean("${key}Bottom", d.bottom),
        middle = s.getBoolean("${key}Middle", d.middle),
    )

    private fun SharedPreferences.Editor.putWeb(key: String, c: WebChatConfig) = this
        .putString("${key}Url", c.url).putBoolean("${key}Floating", c.floating).putBoolean("${key}Stream", c.inStream)
        .putFloat("${key}Size", c.size).putInt("${key}Zoom", c.textZoom).putFloat("${key}Bg", c.background)
        .putBoolean("${key}Right", c.right).putBoolean("${key}Bottom", c.bottom).putBoolean("${key}Middle", c.middle)
}
