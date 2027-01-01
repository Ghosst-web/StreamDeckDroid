package io.streamdeckdroid.chat

import io.streamdeckdroid.accounts.Platform
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.json.JSONObject

/**
 * Lectura del chat público de Kick por el WebSocket que usa su web.
 * NO es una API oficial: Kick puede cambiar la clave o el protocolo sin aviso.
 */
object KickProtocol {
    const val URL = "wss://ws-us2.pusher.com/app/34bf7a0ff419a2a775b9?protocol=7&client=js&version=8.4.0&flash=false"
    private val EMOTE = Regex("\\[emote:\\d+:([^\\]]*)]")

    fun subscribe(chatroomId: Long): String = JSONObject()
        .put("event", "pusher:subscribe")
        .put("data", JSONObject().put("auth", "").put("channel", "chatrooms.$chatroomId.v2"))
        .toString()

    fun eventName(frame: String): String = runCatching { JSONObject(frame).optString("event") }.getOrDefault("")

    fun parse(frame: String, nowMs: Long): ChatEvent? = runCatching {
        val root = JSONObject(frame)
        val data = JSONObject(root.optString("data", "{}")) // Pusher envía "data" como texto JSON
        when (root.optString("event").substringAfterLast('\\')) {
            "ChatMessageEvent" -> {
                val sender = data.getJSONObject("sender")
                val color = sender.optJSONObject("identity")?.optString("color").orEmpty()
                ChatEvent.Message(
                    ChatMessage(
                        id = data.getString("id"),
                        platform = Platform.KICK,
                        author = sender.getString("username"),
                        text = data.getString("content").replace(EMOTE, "$1"),
                        timestampMs = nowMs,
                        colorArgb = color.removePrefix("#").toIntOrNull(16)?.let { it or (0xFF shl 24) },
                    ),
                )
            }
            "MessageDeletedEvent" -> ChatEvent.Deleted(Platform.KICK, data.getJSONObject("message").getString("id"))
            else -> null
        }
    }.getOrNull()
}

class KickPublicChatConnector(
    private val socket: LineSocket,
    override val name: String = "Kick",
    private val chatroomId: suspend () -> Long,
) : ChatConnector {
    override val platform = Platform.KICK
    override val canSend = false

    override fun events(): Flow<ChatEvent> = flow {
        val id = chatroomId()
        socket.lines { }.collect { frame ->
            when (KickProtocol.eventName(frame)) {
                "pusher:connection_established" -> socket.send(KickProtocol.subscribe(id))
                "pusher:ping" -> socket.send("{\"event\":\"pusher:pong\",\"data\":{}}")
                "pusher_internal:subscription_succeeded" -> emit(ChatEvent.Connected)
                "pusher:error" -> throw IOException("Kick rechazó la conexión")
                else -> KickProtocol.parse(frame, System.currentTimeMillis())?.let { emit(it) }
            }
        }
    }

    override suspend fun send(text: String) = throw UnsupportedOperationException("Solo lectura")
}
