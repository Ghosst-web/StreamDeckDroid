package io.streamdeckdroid.app

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.streamdeckdroid.media.FakeTransport
import io.streamdeckdroid.media.TransportFactory

@Module
@InstallIn(SingletonComponent::class)
object TransportModule {
    /** SIMULADO: no emite nada a la red. */
    @Provides fun transportFactory(): TransportFactory = TransportFactory { FakeTransport() }
}
