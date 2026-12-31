package io.streamdeckdroid.overlays

import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.chat.ChatMessage
import io.streamdeckdroid.chat.OverlayStyle
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatOverlayModelTest {
    private fun m(id: String) = ChatMessage(id, Platform.TWITCH, "a", id, 0)

    @Test fun `limita lineas y oculta los antiguos`() {
        val model = ChatOverlayModel()
        val style = OverlayStyle(maxMessages = 2, autoHideMs = 100)
        assertEquals(listOf("2", "3"), model.visible(listOf(m("1"), m("2"), m("3")), style, 0).map { it.id })
        assertEquals(listOf("4"), model.visible(listOf(m("3"), m("4")), style, 150).map { it.id })
        assertEquals(emptyList<String>(), model.visible(listOf(m("3"), m("4")), style, 300).map { it.id })
    }
}
