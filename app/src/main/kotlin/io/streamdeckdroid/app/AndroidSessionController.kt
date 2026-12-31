package io.streamdeckdroid.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Surface
import dagger.hilt.android.qualifiers.ApplicationContext
import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.chat.ChatAggregatorService
import io.streamdeckdroid.chat.FakeChatConnector
import io.streamdeckdroid.chat.TwitchChatConnector
import io.streamdeckdroid.chat.android.OkHttpLineSocket
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.android.CaptureController
import io.streamdeckdroid.media.android.GlSceneCompositor
import io.streamdeckdroid.media.android.SurfaceTarget
import io.streamdeckdroid.overlays.android.ChatBubble
import io.streamdeckdroid.studio.SessionController
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow

@Singleton
class AndroidSessionController @Inject constructor(
    @ApplicationContext private val context: Context,
    scope: CoroutineScope,
    private val chat: ChatAggregatorService,
    private val compositor: GlSceneCompositor,
    private val capture: CaptureController,
) : SessionController {
    /** Peticiones que solo puede atender una Activity. */
    val screenRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val bubble = ChatBubble(context, scope, chat)
    private var chatKey: List<Pair<Platform, String>>? = null

    override fun goLive(config: StreamConfig) = StreamingService.goLive(context, config)
    override fun stopLive() = StreamingService.stop(context)
    override fun requestScreenCapture() { screenRequests.tryEmit(Unit) }
    override fun switchCamera() = capture.switchCamera()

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
        val platforms = destinations.map { it.platform }.filter { it != Platform.GENERIC }.toSet()
        // En Twitch el canal sale del nombre: si cambia, hay que reconectar.
        val key = platforms.sorted().map { p ->
            p to if (p == Platform.TWITCH) destinations.first { it.platform == p }.name else ""
        }
        if (key == chatKey) return
        chatKey = key
        chat.start(
            platforms.map { platform ->
                // El nombre del destino Twitch se usa como canal (lectura anónima).
                // YouTube y Kick usan demo hasta que aportes OAuth / relay (ver README).
                if (platform == Platform.TWITCH) {
                    TwitchChatConnector(OkHttpLineSocket(), destinations.first { it.platform == platform }.name)
                } else {
                    FakeChatConnector(platform)
                }
            },
        )
    }
}
