package io.streamdeckdroid.chat

import io.streamdeckdroid.accounts.Platform
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Parser puro del IRC de Twitch con etiquetas IRCv3. */
object TwitchIrcParser {
    private val LINE = Regex("^(?:@(\\S+) )?(?::(\\S+) )?(\\S+)(?: (.*))?$")

    fun parse(line: String, nowMs: Long): ChatEvent? {
        val g = LINE.find(line.trimEnd('\r', '\n'))?.groupValues ?: return null
        val tags = g[1].split(';').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        return when (g[3]) {
            "PRIVMSG" -> {
                val body = g[4].substringAfter(" :", "")
                val login = g[2].substringBefore('!')
                val badges = tags["badges"].orEmpty()
                ChatEvent.Message(
                    ChatMessage(
                        id = tags["id"] ?: "$login-$nowMs",
                        platform = Platform.TWITCH,
                        author = tags["display-name"]?.ifBlank { null } ?: login,
                        // "/me" llega envuelto en CTCP ACTION
                        text = body.removePrefix("\u0001ACTION ").removeSuffix("\u0001"),
                        timestampMs = tags["tmi-sent-ts"]?.toLongOrNull() ?: nowMs,
                        colorArgb = tags["color"]?.removePrefix("#")?.toIntOrNull(16)?.let { it or (0xFF shl 24) },
                        isModerator = tags["mod"] == "1",
                        isOwner = "broadcaster/" in badges,
                    ),
                )
            }
            "CLEARMSG" -> tags["target-msg-id"]?.let { ChatEvent.Deleted(Platform.TWITCH, it) }
            else -> null
        }
    }
}

/** Socket de líneas; en Android lo implementa OkHttpLineSocket. */
interface LineSocket {
    /** Abre la conexión, ejecuta [onOpen] y emite cada línea hasta que se cierre. */
    fun lines(onOpen: (send: (String) -> Unit) -> Unit): Flow<String>
    fun send(line: String): Boolean
}

/** Sin token se conecta como anónimo (justinfan) y solo lee. */
class TwitchChatConnector(
    private val socket: LineSocket,
    channel: String,
    private val oauthToken: String? = null,
    private val login: String? = null,
) : ChatConnector {
    private val channel = channel.trim().removePrefix("#").lowercase()
    override val platform = Platform.TWITCH
    override val canSend = oauthToken != null && login != null
    override val name get() = "Twitch $channel"

    override fun events(): Flow<ChatEvent> = flow {
        socket.lines { send ->
            send("CAP REQ :twitch.tv/tags twitch.tv/commands")
            if (canSend) {
                send("PASS oauth:$oauthToken")
                send("NICK ${login!!.lowercase()}")
            } else {
                send("NICK justinfan12345")
            }
            send("JOIN #$channel")
        }.collect { line ->
            if (line.startsWith("PING")) socket.send("PONG" + line.removePrefix("PING"))
            else if (" 366 " in line) emit(ChatEvent.Connected) // fin de la lista: ya está dentro del canal
            else TwitchIrcParser.parse(line, System.currentTimeMillis())?.let { emit(it) }
        }
    }

    override suspend fun send(text: String) {
        check(canSend) { "Se necesita un token OAuth" }
        // Quitar saltos de línea evita inyectar comandos IRC.
        check(socket.send("PRIVMSG #$channel :${text.replace('\r', ' ').replace('\n', ' ')}")) { "Sin conexión" }
    }
}
