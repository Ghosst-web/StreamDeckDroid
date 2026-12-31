package io.streamdeckdroid.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KickProtocolTest {
    @Test fun `lee mensajes y emotes`() {
        val data = JSONObject().put("id", "m1").put("content", "hola [emote:37226:KEKW]")
            .put("sender", JSONObject().put("username", "ana"))
        val frame = JSONObject().put("event", "App\\Events\\ChatMessageEvent").put("data", data.toString()).toString()
        val message = (KickProtocol.parse(frame, 5) as ChatEvent.Message).message
        assertEquals("ana", message.author)
        assertEquals("hola KEKW", message.text)
        assertNull(KickProtocol.parse("basura", 0))
    }
}
