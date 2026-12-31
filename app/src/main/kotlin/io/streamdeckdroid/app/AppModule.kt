package io.streamdeckdroid.app

import android.app.Application
import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.streamdeckdroid.accounts.AccountRepository
import io.streamdeckdroid.accounts.DefaultAccountRepository
import io.streamdeckdroid.accounts.android.KeystoreSecretStore
import io.streamdeckdroid.chat.BurnInController
import io.streamdeckdroid.chat.ChatAggregatorService
import io.streamdeckdroid.media.DefaultStreamEngine
import io.streamdeckdroid.media.MultiTargetManager
import io.streamdeckdroid.media.StreamEngine
import io.streamdeckdroid.media.TransportFactory
import io.streamdeckdroid.media.android.AndroidAudioPipeline
import io.streamdeckdroid.media.android.CaptureController
import io.streamdeckdroid.media.android.GlSceneCompositor
import io.streamdeckdroid.media.android.MediaCodecEncoderPipeline
import io.streamdeckdroid.media.android.SessionClock
import io.streamdeckdroid.overlays.android.ChatOverlayRenderer
import io.streamdeckdroid.studio.SessionController
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@HiltAndroidApp
class StreamDeckApp : Application()

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Provides @Singleton fun clock(): SessionClock = SessionClock()
    @Provides @Singleton fun compositor(): GlSceneCompositor = GlSceneCompositor()
    @Provides @Singleton fun capture(@ApplicationContext c: Context, g: GlSceneCompositor): CaptureController = CaptureController(c, g)

    @Provides @Singleton fun accounts(@ApplicationContext c: Context): AccountRepository =
        DefaultAccountRepository(KeystoreSecretStore(c))

    @Provides @Singleton fun engine(
        scope: CoroutineScope,
        clock: SessionClock,
        compositor: GlSceneCompositor,
        capture: CaptureController,
        transports: TransportFactory,
    ): StreamEngine = DefaultStreamEngine(
        MediaCodecEncoderPipeline(clock),
        compositor,
        AndroidAudioPipeline(clock) { capture.projection },
        MultiTargetManager(scope, transports),
    )

    @Provides @Singleton fun chat(scope: CoroutineScope): ChatAggregatorService = ChatAggregatorService(scope)

    @Provides @Singleton fun burnIn(scope: CoroutineScope, chat: ChatAggregatorService, compositor: GlSceneCompositor): BurnInController =
        ChatOverlayRenderer(scope, chat, compositor)

    @Provides @Singleton fun session(impl: AndroidSessionController): SessionController = impl
}
