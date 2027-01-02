package io.streamdeckdroid.app

import android.media.MediaCodec
import com.pedro.common.ConnectChecker
import com.pedro.rtmp.rtmp.RtmpClient
import com.pedro.srt.srt.SrtClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.streamdeckdroid.accounts.IngestUrl
import io.streamdeckdroid.accounts.Protocol
import io.streamdeckdroid.media.EncodedPacket
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.StreamTransport
import io.streamdeckdroid.media.TrackType
import io.streamdeckdroid.media.TransportFactory
import io.streamdeckdroid.media.VideoCodec
import io.streamdeckdroid.media.VideoFormatInfo
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout

/*
 * Adaptador sobre los clientes de protocolo de RootEncoder (Apache-2.0): se les entregan
 * muestras ya codificadas, así una sola codificación sirve a N destinos.
 */

internal class Events : ConnectChecker {
    val connected = CompletableDeferred<Unit>()
    @Volatile var lost = false

    override fun onConnectionStarted(url: String) = Unit
    override fun onConnectionSuccess() { connected.complete(Unit) }
    override fun onConnectionFailed(reason: String) = fail(reason)
    override fun onNewBitrate(bitrate: Long) = Unit
    override fun onDisconnect() = fail("Desconectado")
    override fun onAuthError() = fail("Clave rechazada")
    override fun onAuthSuccess() = Unit

    private fun fail(reason: String) {
        lost = true
        connected.completeExceptionally(IOException(reason))
    }
}

internal abstract class RootEncoderTransport : StreamTransport {
    protected val events = Events()

    override suspend fun connect(url: String, config: StreamConfig, format: VideoFormatInfo) {
        require(config.codec == VideoCodec.H264) { "Este adaptador solo está preparado para H.264" }
        setup(config, format)
        open(url)
        withTimeout(10_000) { events.connected.await() }
    }

    override suspend fun send(packet: EncodedPacket) {
        if (events.lost) throw IOException("conexión perdida")
        val info = MediaCodec.BufferInfo()
        info.set(0, packet.data.size, packet.ptsUs, if (packet.isKeyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        // Copia por destino: la librería encola el buffer y no debe compartirlo.
        val buffer = ByteBuffer.wrap(packet.data.clone())
        if (packet.type == TrackType.VIDEO) sendVideo(buffer, info) else sendAudio(buffer, info)
    }

    protected abstract fun setup(config: StreamConfig, format: VideoFormatInfo)
    protected abstract fun open(url: String)
    protected abstract fun sendVideo(buffer: ByteBuffer, info: MediaCodec.BufferInfo)
    protected abstract fun sendAudio(buffer: ByteBuffer, info: MediaCodec.BufferInfo)
}

private class RtmpTransport : RootEncoderTransport() {
    private val client = RtmpClient(events)
    override fun setup(config: StreamConfig, format: VideoFormatInfo) {
        client.setAudioInfo(config.sampleRate, false)
        client.setVideoInfo(ByteBuffer.wrap(format.sps), format.pps?.let(ByteBuffer::wrap), format.vps?.let(ByteBuffer::wrap))
    }
    override fun open(url: String) = client.connect(url)
    override fun sendVideo(buffer: ByteBuffer, info: MediaCodec.BufferInfo) = client.sendVideo(buffer, info)
    override fun sendAudio(buffer: ByteBuffer, info: MediaCodec.BufferInfo) = client.sendAudio(buffer, info)
    override fun isCongested() = client.hasCongestion()
    override fun close() = client.disconnect()
}

private class SrtTransport : RootEncoderTransport() {
    private val client = SrtClient(events)
    override fun setup(config: StreamConfig, format: VideoFormatInfo) {
        client.setAudioInfo(config.sampleRate, false)
        client.setVideoInfo(ByteBuffer.wrap(format.sps), format.pps?.let(ByteBuffer::wrap), format.vps?.let(ByteBuffer::wrap))
    }
    override fun open(url: String) = client.connect(url)
    override fun sendVideo(buffer: ByteBuffer, info: MediaCodec.BufferInfo) = client.sendVideo(buffer, info)
    override fun sendAudio(buffer: ByteBuffer, info: MediaCodec.BufferInfo) = client.sendAudio(buffer, info)
    override fun isCongested() = client.hasCongestion()
    override fun close() = client.disconnect()
}

@Module
@InstallIn(SingletonComponent::class)
object TransportModule {
    @Provides fun transportFactory(): TransportFactory = TransportFactory { destination ->
        if (IngestUrl.protocolOf(destination.serverUrl) == Protocol.SRT) SrtTransport() else RtmpTransport()
    }
}
