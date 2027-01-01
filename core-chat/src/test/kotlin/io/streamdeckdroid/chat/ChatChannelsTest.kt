package io.streamdeckdroid.chat

import io.streamdeckdroid.accounts.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatChannelsTest {
    @Test fun `guarda canales y descarta lineas corruptas`() {
        val list = listOf(ChatChannel(Platform.TWITCH, "ana"), ChatChannel(Platform.KICK, "beto", "123"))
        assertEquals(list, ChatChannels.decode(ChatChannels.encode(list) + "\nbasura\nX|y|"))
    }

    @Test fun `extrae el id de un enlace de YouTube`() {
        val id = "abcDEF12_-x"
        listOf(id, "https://youtu.be/$id", "https://www.youtube.com/watch?v=$id&t=1", "https://youtube.com/live/$id?si=1")
            .forEach { assertEquals(id, ChatChannels.youTubeVideoId(it)) }
        assertNull(ChatChannels.youTubeVideoId("https://youtube.com/@canal"))
    }
}
