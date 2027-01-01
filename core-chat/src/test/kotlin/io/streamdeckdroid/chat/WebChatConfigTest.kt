package io.streamdeckdroid.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebChatConfigTest {
    @Test fun `acepta https y http solo en la red local`() {
        listOf("http://127.0.0.1:4848/overlay", "http://192.168.1.20:4848/overlay", "http://localhost/x", "https://example.com/chat")
            .forEach { assertTrue(it, WebChatConfig.isValidUrl(it)) }
        listOf("http://example.com/chat", "http://172.32.0.1/", "http://127.0.0.1.evil.com/", "file:///sdcard/a", "127.0.0.1:4848", "")
            .forEach { assertFalse(it, WebChatConfig.isValidUrl(it)) }
    }

    @Test fun `el cuadro conserva su forma en horizontal y vertical`() {
        val alerts = WebChatConfig(size = 0.9f, ratio = 1.4f, center = true, middle = true)
        for (vertical in listOf(false, true)) {
            val box = alerts.box(vertical)
            val w = box.width * if (vertical) 720 else 1280
            val h = box.height * if (vertical) 1280 else 720
            assertEquals(1.4f, w / h, 0.01f)
            assertEquals(0.5f, box.x + box.width / 2, 0.001f)
            assertEquals(0.5f, box.y + box.height / 2, 0.001f)
        }
    }
}
