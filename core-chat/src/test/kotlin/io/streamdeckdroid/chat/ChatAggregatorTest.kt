package io.streamdeckdroid.chat

import io.streamdeckdroid.accounts.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatAggregatorTest {
    private fun msg(id: String, text: String, author: String = "ana", p: Platform = Platform.TWITCH, ts: Long = 0) =
        ChatMessage(id, p, author, text, ts)

    private class ListConnector(
        override val platform: Platform,
        private val items: List<ChatEvent>,
        private val failFirst: Boolean = false,
        override val canSend: Boolean = true,
    ) : ChatConnector {
        val sent = mutableListOf<String>()
        var attempts = 0
        override fun events(): Flow<ChatEvent> = flow {
            if (failFirst && attempts++ == 0) error("red caída")
            items.asFlow().collect { emit(it) }
            delay(Long.MAX_VALUE)
        }
        override suspend fun send(text: String) { sent += text }
    }

    private fun withService(
        commands: CommandProcessor = CommandProcessor(),
        capacity: Int = 200,
        block: suspend (ChatAggregatorService) -> Unit,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(5_000) { block(ChatAggregatorService(scope, commands = commands, capacity = capacity, retryBaseMs = 5)) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun `une plataformas, deduplica y filtra repeticiones`() = withService { service ->
        val a = ListConnector(Platform.TWITCH, listOf(msg("1", "hola"), msg("1", "otra"), msg("2", "hola"), msg("3", "fin")).map { ChatEvent.Message(it) })
        val b = ListConnector(Platform.KICK, listOf(ChatEvent.Message(msg("1", "hola", p = Platform.KICK))))
        service.start(listOf(a, b))
        val result = service.messages.first { it.size >= 3 }
        delay(50)
        assertEquals(3, service.messages.value.size)
        assertEquals(setOf("TWITCH:hola", "TWITCH:fin", "KICK:hola"), result.map { "${it.platform}:${it.text}" }.toSet())
    }

    @Test fun `reintenta, respeta capacidad y borra mensajes moderados`() = withService(capacity = 2) { service ->
        val events = listOf(
            ChatEvent.Message(msg("1", "a")), ChatEvent.Message(msg("2", "b")),
            ChatEvent.Message(msg("3", "c")), ChatEvent.Deleted(Platform.TWITCH, "2"),
        )
        service.start(listOf(ListConnector(Platform.TWITCH, events, failFirst = true)))
        service.messages.first { list -> list.map { it.id } == listOf("3") }
        Unit
    }

    @Test fun `responde comandos y reporta destinos sin envio`() = withService(CommandProcessor(mapOf("redes" to "@yo"))) { service ->
        val twitch = ListConnector(Platform.TWITCH, listOf(ChatEvent.Message(msg("1", "!redes"))))
        val kick = ListConnector(Platform.KICK, emptyList(), canSend = false)
        service.start(listOf(twitch, kick))
        service.messages.first { it.isNotEmpty() }
        while (twitch.sent.isEmpty()) delay(5)
        assertEquals(setOf(Platform.KICK), service.send("hola"))
        assertEquals(listOf("@yo", "hola"), twitch.sent)
    }

    @Test fun `parser de Twitch lee etiquetas`() {
        val line = "@badges=broadcaster/1;color=#FF0000;display-name=Ana;id=x1;mod=0;tmi-sent-ts=42 :ana!ana@ana.tmi.twitch.tv PRIVMSG #canal :hola: mundo"
        val m = (TwitchIrcParser.parse(line, 0) as ChatEvent.Message).message
        assertEquals("Ana", m.author)
        assertEquals("hola: mundo", m.text)
        assertEquals(42L, m.timestampMs)
        assertEquals(0xFFFF0000.toInt(), m.colorArgb)
        assertEquals(true, m.isOwner)
        assertNull(TwitchIrcParser.parse("PING :tmi.twitch.tv", 0))
    }
}
