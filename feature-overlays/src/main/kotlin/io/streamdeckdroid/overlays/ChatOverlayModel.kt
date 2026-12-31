package io.streamdeckdroid.overlays

import io.streamdeckdroid.chat.ChatMessage
import io.streamdeckdroid.chat.OverlayStyle

/** Decide qué se ve. Puro, para probarlo sin Android. Usa la hora de llegada local, no la del servidor. */
class ChatOverlayModel {
    private val firstSeen = LinkedHashMap<String, Long>()

    fun visible(messages: List<ChatMessage>, style: OverlayStyle, nowMs: Long): List<ChatMessage> {
        val keys = messages.map { "${it.platform}:${it.id}" }
        firstSeen.keys.retainAll(keys.toSet())
        keys.forEach { firstSeen.getOrPut(it) { nowMs } }
        return messages.filterIndexed { i, _ -> style.autoHideMs <= 0 || nowMs - firstSeen.getValue(keys[i]) < style.autoHideMs }
            .takeLast(style.maxMessages)
    }
}
