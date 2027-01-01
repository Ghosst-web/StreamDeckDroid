package io.streamdeckdroid.chat

import io.streamdeckdroid.accounts.Platform

/**
 * Canal que solo se lee en el chat. [target] es el usuario (Twitch, Kick) o el enlace del
 * directo (YouTube). [roomId] es el ID de sala de Kick, opcional.
 */
data class ChatChannel(val platform: Platform, val target: String, val roomId: String = "") {
    val key: String get() = "$platform:${target.trim().lowercase()}"
}

object ChatChannels {
    fun encode(list: List<ChatChannel>): String =
        list.joinToString("\n") { "${it.platform.name}|${clean(it.target)}|${clean(it.roomId)}" }

    fun decode(raw: String): List<ChatChannel> = raw.lineSequence().mapNotNull { line ->
        val parts = line.split('|')
        if (parts.size != 3 || parts[1].isBlank()) return@mapNotNull null
        runCatching { ChatChannel(Platform.valueOf(parts[0]), parts[1], parts[2]) }.getOrNull()
    }.toList()

    private fun clean(s: String) = s.replace("|", "").replace("\n", "").trim()

    /** Acepta enlaces watch?v=, youtu.be/, /live/ o el ID de 11 caracteres. */
    fun youTubeVideoId(input: String): String? {
        val text = input.trim()
        if (Regex("[A-Za-z0-9_-]{11}").matches(text)) return text
        return Regex("(?:[?&]v=|youtu\\.be/|/live/)([A-Za-z0-9_-]{11})").find(text)?.groupValues?.get(1)
    }
}
