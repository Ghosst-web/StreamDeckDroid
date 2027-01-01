package io.streamdeckdroid.chat

import io.streamdeckdroid.accounts.Platform
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** Conector local para compilar, probar y enseñar la app sin claves. */
class FakeChatConnector(override val platform: Platform, private val intervalMs: Long = 2_500) : ChatConnector {
    override val canSend = true
    private val echo = MutableSharedFlow<ChatEvent>(extraBufferCapacity = 32)

    override fun events(): Flow<ChatEvent> = flow {
        if (intervalMs <= 0) emitAll(echo)
        var n = 0
        while (true) {
            delay(intervalMs)
            val text = SAMPLES[n % SAMPLES.size]
            emit(ChatEvent.Message(ChatMessage("demo-$platform-$n", platform, "Ejemplo ${n % 7 + 1}", text, System.currentTimeMillis())))
            n++
        }
    }

    override suspend fun send(text: String) {
        echo.emit(ChatEvent.Message(ChatMessage("me-${System.nanoTime()}", platform, "Tú", text, System.currentTimeMillis(), isOwner = true)))
    }

    private companion object { val SAMPLES = listOf("¡Hola!", "Se ve genial", "¿Qué juego es?", "GG", "Saludos desde Jalapa") }
}

/** Página de chat de YouTube. La implementación HTTP real va detrás de [YouTubeChatApi]. */
data class YouTubePage(val messages: List<ChatMessage>, val nextPageToken: String?, val pollingIntervalMs: Long)

interface YouTubeChatApi {
    /** liveChatMessages.list */
    suspend fun list(liveChatId: String, pageToken: String?): YouTubePage
    /** liveChatMessages.insert (requiere OAuth) */
    suspend fun insert(liveChatId: String, text: String)
}

class YouTubeChatConnector(
    private val api: YouTubeChatApi,
    override val name: String = "YouTube",
    private val minPollMs: Long = 10_000,
    private val liveChatId: suspend () -> String,
) : ChatConnector {
    override val platform = Platform.YOUTUBE
    override val canSend = false // enviar exige iniciar sesión (OAuth)

    override fun events(): Flow<ChatEvent> = flow {
        val chatId = liveChatId()
        var token: String? = null
        while (true) {
            val page = api.list(chatId, token)
            emit(ChatEvent.Connected)
            page.messages.forEach { emit(ChatEvent.Message(it)) }
            token = page.nextPageToken
            // Respetar el intervalo del servidor: consultar antes gasta cuota y puede dar error.
            // Mínimo de 10 s para no agotar la cuota diaria.
            delay(page.pollingIntervalMs.coerceAtLeast(minPollMs))
        }
    }

    override suspend fun send(text: String) = api.insert(liveChatId(), text)
}

/**
 * La API pública de Kick entrega el chat por webhooks, que necesitan un servidor HTTPS.
 * [KickRelay] representa tu backend (webhook -> WebSocket/SSE hacia la app).
 */
interface KickRelay {
    fun events(): Flow<ChatEvent>
    suspend fun send(text: String)
}

class KickChatConnector(private val relay: KickRelay) : ChatConnector {
    override val platform = Platform.KICK
    override val canSend = true
    override fun events() = relay.events()
    override suspend fun send(text: String) = relay.send(text)
}
