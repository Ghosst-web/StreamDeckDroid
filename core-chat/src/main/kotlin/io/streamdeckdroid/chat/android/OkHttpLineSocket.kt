package io.streamdeckdroid.chat.android

import io.streamdeckdroid.chat.LineSocket
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

class OkHttpLineSocket(
    private val url: String = "wss://irc-ws.chat.twitch.tv:443",
    private val client: OkHttpClient = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build(),
) : LineSocket {
    @Volatile private var socket: WebSocket? = null

    override fun lines(onOpen: (send: (String) -> Unit) -> Unit): Flow<String> = callbackFlow {
        val ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = onOpen { webSocket.send(it) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                text.split("\r\n").filter { it.isNotEmpty() }.forEach { trySend(it) }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close(IOException("cerrado $code")) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close(t) }
        })
        socket = ws
        awaitClose { ws.cancel(); socket = null }
    }.buffer(Channel.BUFFERED)

    override fun send(line: String): Boolean = socket?.send(line) ?: false
}
