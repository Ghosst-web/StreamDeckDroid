package io.streamdeckdroid.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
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
import io.streamdeckdroid.chat.android.KickChannels
import io.streamdeckdroid.chat.TwitchChatConnector
import io.streamdeckdroid.chat.android.OkHttpLineSocket
import io.streamdeckdroid.media.EngineState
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
        onHide = { _controlsVisible.value = false },
    )

    init {
        loadStartImage()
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
        _controlsVisible.value = visible
        return visible
    }

    fun startFromControls() {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) capture.startCamera()
        goLive(streamConfig)
    }

    private var chatKey: List<String>? = null

    override fun goLive(config: StreamConfig) = StreamingService.goLive(context, config)
    override fun stopLive() = StreamingService.stop(context)
    override fun requestScreenCapture() { screenRequests.tryEmit(Unit) }
    override fun switchCamera() = capture.switchCamera()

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

    private val webChat = WebChatOverlay(context, compositor)

    override fun setWebChat(config: WebChatConfig, askPermission: Boolean): Boolean {
        if (config.active && !webChat.canShow()) {
            if (askPermission) openOverlaySettings()
            return false
        }
        webChat.apply(config)
        return true
    }

    override fun reloadWebChat() = webChat.reload()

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
            web = WebChatConfig(
                url = settings.getString("webUrl", "").orEmpty(),
                floating = settings.getBoolean("webFloating", false),
                inStream = settings.getBoolean("webStream", false),
                size = settings.getFloat("webSize", 0.6f),
                textZoom = settings.getInt("webZoom", 100),
                background = settings.getFloat("webBg", 0f),
                right = settings.getBoolean("webRight", false),
                bottom = settings.getBoolean("webBottom", true),
            ),
        )
    }

    override fun savePrefs(prefs: StudioPrefs) {
        this.prefs.edit()
            .putFloat("opacity", prefs.overlay.opacity).putFloat("textSize", prefs.overlay.textSize)
            .putLong("autoHide", prefs.overlay.autoHideMs).putBoolean("dark", prefs.overlay.darkTheme)
            .putBoolean("burnIn", prefs.burnIn).putFloat("camX", prefs.cameraX).putFloat("camY", prefs.cameraY)
            .putFloat("camSize", prefs.cameraSize).putString("kickRoom", prefs.kickChatroom)
            .putString("channels", ChatChannels.encode(prefs.channels)).putString("ytKey", prefs.youTubeKey)
            .putString("webUrl", prefs.web.url).putBoolean("webFloating", prefs.web.floating)
            .putBoolean("webStream", prefs.web.inStream).putFloat("webSize", prefs.web.size)
            .putInt("webZoom", prefs.web.textZoom).putFloat("webBg", prefs.web.background)
            .putBoolean("webRight", prefs.web.right).putBoolean("webBottom", prefs.web.bottom)
            .apply()
    }
}
