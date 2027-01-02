package io.streamdeckdroid.media

import io.streamdeckdroid.accounts.Destination
import kotlinx.coroutines.delay

/** Una conexión de salida. Para cambiar de backend RTMP/SRT basta con otra implementación. */
interface StreamTransport {
    /** Suspende hasta estar conectado; lanza excepción si falla. */
    suspend fun connect(url: String, config: StreamConfig, format: VideoFormatInfo)
    /** Lanza excepción si la conexión se ha perdido. */
    suspend fun send(packet: EncodedPacket)
    /** true si la red no está sacando los datos tan rápido como llegan. */
    fun isCongested(): Boolean = false
    fun close()
}

fun interface TransportFactory {
    fun create(destination: Destination): StreamTransport
}

/** Transporte local: no abre sockets. Permite compilar, probar y ensayar la UI. */
class FakeTransport(private val failConnects: Int = 0, private val sendDelayMs: Long = 0) : StreamTransport {
    val sent = java.util.Collections.synchronizedList(mutableListOf<EncodedPacket>())
    private var attempts = 0
    @Volatile var closed = false
        private set

    override suspend fun connect(url: String, config: StreamConfig, format: VideoFormatInfo) {
        if (attempts++ < failConnects) throw java.io.IOException("fallo simulado")
        closed = false
    }

    override suspend fun send(packet: EncodedPacket) {
        if (sendDelayMs > 0) delay(sendDelayMs)
        sent += packet
        while (sent.size > 500) sent.removeAt(0)
    }

    override fun close() { closed = true }
}
