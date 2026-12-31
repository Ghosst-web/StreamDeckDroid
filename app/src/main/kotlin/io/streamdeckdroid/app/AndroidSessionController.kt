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
import dagger.hilt.android.qualifiers.ApplicationContext
import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.chat.ChatAggregatorService
import io.streamdeckdroid.chat.KickProtocol
import io.streamdeckdroid.chat.KickPublicChatConnector
import io.streamdeckdroid.chat.OverlayStyle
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
import io.streamdeckdroid.studio.SessionController
import io.streamdeckdroid.studio.StudioPrefs
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asStateFlow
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

    init {
        loadStartImage()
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
        val twitch = destinations.firstOrNull { it.platform == Platform.TWITCH }?.name.orEmpty()
        val kick = destinations.firstOrNull { it.platform == Platform.KICK }?.name.orEmpty()
        val manualId = loadPrefs().kickChatroom
        val key = listOf(twitch, kick, manualId)
        if (key == chatKey) return
        chatKey = key
        chat.start(
            buildList {
                if (twitch.isNotEmpty()) add(TwitchChatConnector(OkHttpLineSocket(), twitch))
                if (kick.isNotEmpty()) {
                    add(KickPublicChatConnector(OkHttpLineSocket(KickProtocol.URL)) { manualId.toLongOrNull() ?: KickChannels.chatroomId(kick) })
                }
            },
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
        )
    }

    override fun savePrefs(prefs: StudioPrefs) {
        this.prefs.edit()
            .putFloat("opacity", prefs.overlay.opacity).putFloat("textSize", prefs.overlay.textSize)
            .putLong("autoHide", prefs.overlay.autoHideMs).putBoolean("dark", prefs.overlay.darkTheme)
            .putBoolean("burnIn", prefs.burnIn).putFloat("camX", prefs.cameraX).putFloat("camY", prefs.cameraY)
            .putFloat("camSize", prefs.cameraSize).putString("kickRoom", prefs.kickChatroom)
            .apply()
    }
}
