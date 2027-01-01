package io.streamdeckdroid.chat

import io.streamdeckdroid.accounts.Platform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ConnectorState { CONNECTING, CONNECTED, RETRYING }

/**
 * Servicio de dominio (no es un android.app.Service): une N conectores en una sola lista ordenada
 * por llegada, acotada para no crecer sin límite durante directos largos.
 */
class ChatAggregatorService(
    private val scope: CoroutineScope,
    private val filter: SpamFilter = SpamFilter(),
    private val commands: CommandProcessor = CommandProcessor(),
    private val capacity: Int = 200,
    private val retryBaseMs: Long = 1_000,
) {
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private val _status = MutableStateFlow<Map<String, ConnectorState>>(emptyMap())
    val status: StateFlow<Map<String, ConnectorState>> = _status.asStateFlow()

    private val lock = Any() // filtro y comandos no son thread-safe
    @Volatile private var connectors: List<ChatConnector> = emptyList()
    private var jobs: List<Job> = emptyList()

    @Synchronized
    fun start(newConnectors: List<ChatConnector>) {
        stop()
        _messages.value = emptyList()
        connectors = newConnectors
        jobs = newConnectors.map { scope.launch { run(it) } }
    }

    @Synchronized
    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        connectors = emptyList()
        _status.value = emptyMap()
    }

    /** Envía a las plataformas indicadas; devuelve las que fallaron o no permiten enviar. */
    suspend fun send(text: String, platforms: Set<Platform>? = null): Set<Platform> {
        if (text.isBlank()) return emptySet()
        val failed = mutableSetOf<Platform>()
        for (c in connectors.filter { platforms == null || it.platform in platforms }) {
            try {
                check(c.canSend) { "solo lectura" }
                c.send(text.trim())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += c.platform
            }
        }
        return failed
    }

    private suspend fun CoroutineScope.run(connector: ChatConnector) {
        var attempt = 0
        while (isActive) {
            setStatus(connector.name, ConnectorState.CONNECTING)
            try {
                connector.events().collect { event ->
                    attempt = 0
                    setStatus(connector.name, ConnectorState.CONNECTED)
                    handle(connector, event)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Se reintenta abajo; el detalle no se registra para no filtrar tokens.
            }
            setStatus(connector.name, ConnectorState.RETRYING)
            delay(retryBaseMs * (1L shl attempt.coerceAtMost(5)))
            attempt++
        }
    }

    private fun handle(connector: ChatConnector, event: ChatEvent) {
        when (event) {
            ChatEvent.Connected -> Unit // el estado ya se actualizó al recibirlo
            is ChatEvent.Deleted -> _messages.update { list ->
                list.filterNot { it.platform == event.platform && it.id == event.messageId }
            }
            is ChatEvent.Message -> {
                val m = event.message
                val reply = synchronized(lock) {
                    val duplicate = _messages.value.any { it.platform == m.platform && it.id == m.id }
                    if (duplicate || !filter.allows(m)) return
                    _messages.update { (it + m).takeLast(capacity) }
                    if (connector.canSend) commands.replyFor(m) else null
                }
                if (reply != null) scope.launch { runCatching { connector.send(reply) } }
            }
        }
    }

    private fun setStatus(name: String, state: ConnectorState) = _status.update { it + (name to state) }
}
