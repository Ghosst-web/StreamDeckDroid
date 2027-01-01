package io.streamdeckdroid.chat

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
}
