package io.streamdeckdroid.media

import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.accounts.IngestUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    private val maxRetries: Int = 8,
    private val retryBaseMs: Long = 1_000,
) : PacketSink {
    private class Target(val destination: Destination, queueSize: Int) {
        val queue = Channel<EncodedPacket>(queueSize)
        @Volatile var needsKeyframe = true
        @Volatile var connected = false
        var job: Job? = null
    }

    private val targets = java.util.concurrent.ConcurrentHashMap<String, Target>()
    private val _status = MutableStateFlow<Map<String, TargetStatus>>(emptyMap())
    val status: StateFlow<Map<String, TargetStatus>> = _status.asStateFlow()

    @Volatile private var format = CompletableDeferred<VideoFormatInfo>()
    @Volatile var onKeyframeNeeded: () -> Unit = {}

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

    fun stopAll() {
        targets.keys.toList().forEach(::remove)
        format = CompletableDeferred() // la próxima sesión tendrá otro SPS/PPS
    }

    override fun onVideoFormat(info: VideoFormatInfo) { format.complete(info) }

    override fun onPacket(packet: EncodedPacket) {
        for (t in targets.values) {
            if (!t.connected) continue
            if (t.needsKeyframe) {
                // Tras conectar o perder vídeo, se reanuda solo desde un fotograma clave.
                if (packet.type != TrackType.VIDEO || !packet.isKeyframe) continue
                t.needsKeyframe = false
            }
            if (!t.queue.trySend(packet).isSuccess) {
                count(t, dropped = 1)
                if (packet.type == TrackType.VIDEO) {
                    t.needsKeyframe = true
                    onKeyframeNeeded()
                }
            }
        }
    }

    private suspend fun CoroutineScope.run(target: Target, config: StreamConfig) {
        var attempt = 0
        while (isActive) {
            var transport: StreamTransport? = null
            try {
                val info = format.await()
                transport = factory.create(target.destination)
                transport.connect(IngestUrl.build(target.destination), config, info)
                while (target.queue.tryReceive().isSuccess) Unit // descartar restos antiguos
                target.needsKeyframe = true
                target.connected = true
                setState(target, TargetState.LIVE)
                onKeyframeNeeded()
                for (packet in target.queue) {
                    transport.send(packet)
                    attempt = 0
                    count(target, bytes = packet.data.size.toLong())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // El mensaje se muestra al usuario, nunca con la clave.
                val key = target.destination.streamKey
                val reason = (e.message ?: e.javaClass.simpleName).let { if (key.isBlank()) it else it.replace(key, "***") }
                edit(target) { it.copy(detail = reason.take(160)) }
            } finally {
                target.connected = false
                transport?.close()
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
