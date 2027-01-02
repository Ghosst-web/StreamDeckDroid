package io.streamdeckdroid.media

import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.accounts.IngestUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class TargetState { CONNECTING, LIVE, RETRYING, FAILED }

data class TargetStatus(val name: String, val state: TargetState, val droppedPackets: Long = 0, val sentBytes: Long = 0, val detail: String? = null)

/**
 * Simulcast 1..N. Cada destino tiene su corrutina y su cola acotada, así un destino lento
 * pierde paquetes propios sin frenar a los demás ni al codificador.
 */
class MultiTargetManager(
    private val scope: CoroutineScope,
    private val factory: TransportFactory,
    private val queueSize: Int = 120,
    // Con esperas de hasta 32 s, aguanta cortes de red de unos 15 minutos.
    private val maxRetries: Int = 30,
    private val retryBaseMs: Long = 1_000,
) : PacketSink {
    private class Target(val destination: Destination, queueSize: Int) {
        val queue = Channel<EncodedPacket>(queueSize)
        @Volatile var needsKeyframe = true
        @Volatile var connected = false
        var job: Job? = null
        @Volatile var transport: StreamTransport? = null
        @Volatile var dropped = false
    }

    private val targets = java.util.concurrent.ConcurrentHashMap<String, Target>()
    private val _status = MutableStateFlow<Map<String, TargetStatus>>(emptyMap())
    val status: StateFlow<Map<String, TargetStatus>> = _status.asStateFlow()

    // Índice 0: video horizontal; 1: vertical. El audio es el mismo para todos.
    @Volatile private var formats = newFormats()
    @Volatile var onKeyframeNeeded: (vertical: Boolean) -> Unit = {}
    private val portraitSink = object : PacketSink {
        override fun onVideoFormat(info: VideoFormatInfo) { formats[1].complete(info) }
        override fun onPacket(packet: EncodedPacket) = deliver(packet, vertical = true)
    }

    /** Dónde debe escribir el codificador de cada formato. */
    fun sink(vertical: Boolean): PacketSink = if (vertical) portraitSink else this

    private fun newFormats() = List(2) { CompletableDeferred<VideoFormatInfo>() }

    fun add(destination: Destination, config: StreamConfig) {
        if (targets.containsKey(destination.id)) return
        val target = Target(destination, queueSize)
        targets[destination.id] = target
        _status.update { it + (destination.id to TargetStatus(destination.name, TargetState.CONNECTING)) }
        target.job = scope.launch { run(target, config) }
    }

    fun remove(id: String) {
        targets.remove(id)?.job?.cancel()
        _status.update { it - id }
    }

    /** ¿Algún destino no da abasto desde la última consulta? */
    fun congested(): Boolean {
        var result = false
        for (t in targets.values) {
            if (t.dropped || (t.connected && t.transport?.isCongested() == true)) result = true
            t.dropped = false
        }
        return result
    }

    fun stopAll() {
        targets.keys.toList().forEach(::remove)
        formats = newFormats() // la próxima sesión tendrá otro SPS/PPS
    }

    override fun onVideoFormat(info: VideoFormatInfo) { formats[0].complete(info) }

    override fun onPacket(packet: EncodedPacket) = deliver(packet, vertical = false)

    /** [vertical] indica de qué codificador viene el video. */
    private fun deliver(packet: EncodedPacket, vertical: Boolean) {
        for (t in targets.values) {
            if (!t.connected) continue
            if (packet.type == TrackType.VIDEO && t.destination.vertical != vertical) continue
            if (t.needsKeyframe) {
                // Tras conectar o perder vídeo, se reanuda solo desde un fotograma clave.
                if (packet.type != TrackType.VIDEO || !packet.isKeyframe) continue
                t.needsKeyframe = false
            }
            if (!t.queue.trySend(packet).isSuccess) {
                count(t, dropped = 1)
                t.dropped = true
                if (packet.type == TrackType.VIDEO) {
                    t.needsKeyframe = true
                    onKeyframeNeeded(vertical)
                }
            }
        }
    }

    private suspend fun CoroutineScope.run(target: Target, config: StreamConfig) {
        var attempt = 0
        while (isActive) {
            var transport: StreamTransport? = null
            try {
                val info = formats[if (target.destination.vertical) 1 else 0].await()
                transport = factory.create(target.destination)
                transport.connect(IngestUrl.build(target.destination), config, info)
                while (target.queue.tryReceive().isSuccess) Unit // descartar restos antiguos
                target.needsKeyframe = true
                target.transport = transport
                target.connected = true
                setState(target, TargetState.LIVE)
                onKeyframeNeeded(target.destination.vertical)
                for (packet in target.queue) {
                    transport.send(packet)
                    attempt = 0
                    count(target, bytes = packet.data.size.toLong())
                }
            } catch (e: TimeoutCancellationException) {
                // Es un CancellationException, pero solo significa que el servidor no contestó.
                edit(target) { it.copy(detail = "El servidor no respondió a tiempo") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // El mensaje se muestra al usuario, nunca con la clave.
                val key = target.destination.streamKey
                val reason = (e.message ?: e.javaClass.simpleName).let { if (key.isBlank()) it else it.replace(key, "***") }
                edit(target) { it.copy(detail = reason.take(160)) }
            } finally {
                target.connected = false
                target.transport = null
                runCatching { transport?.close() }
            }
            if (++attempt > maxRetries) {
                setState(target, TargetState.FAILED)
                return
            }
            setState(target, TargetState.RETRYING)
            delay(retryBaseMs * (1L shl (attempt - 1).coerceAtMost(5)))
        }
    }

    private fun setState(t: Target, state: TargetState) =
        edit(t) { it.copy(state = state, detail = if (state == TargetState.LIVE) null else it.detail) }

    private fun count(t: Target, dropped: Long = 0, bytes: Long = 0) =
        edit(t) { it.copy(droppedPackets = it.droppedPackets + dropped, sentBytes = it.sentBytes + bytes) }

    private fun edit(t: Target, change: (TargetStatus) -> TargetStatus) = _status.update { map ->
        val current = map[t.destination.id] ?: return@update map
        map + (t.destination.id to change(current))
    }
}
