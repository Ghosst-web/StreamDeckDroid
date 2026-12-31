package io.streamdeckdroid.chat

/**
 * Filtro antispam básico: palabras bloqueadas, repetición por autor y mensajes "gritados" con enlaces.
 * No es thread-safe: lo usa únicamente el agregador bajo su candado.
 */
class SpamFilter(
    private val blockedWords: Set<String> = emptySet(),
    private val repeatWindowMs: Long = 30_000,
    private val maxTracked: Int = 500,
) {
    private val lastByAuthor = object : LinkedHashMap<String, Pair<String, Long>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, Long>>) = size > maxTracked
    }

    fun allows(m: ChatMessage): Boolean {
        if (m.isModerator || m.isOwner) return true
        val normalized = m.text.trim().lowercase()
        if (normalized.isEmpty()) return false
        if (blockedWords.any { it.lowercase() in normalized }) return false
        val letters = m.text.filter { it.isLetter() }
        val shouting = letters.length > 15 && letters.count { it.isUpperCase() } > letters.length * 0.8
        if (shouting && "http" in normalized) return false
        val author = "${m.platform}:${m.author.lowercase()}"
        val previous = lastByAuthor.put(author, normalized to m.timestampMs)
        return previous == null || previous.first != normalized || m.timestampMs - previous.second > repeatWindowMs
    }
}

/** Comandos "!nombre". La respuesta se envía solo a la plataforma de origen. */
class CommandProcessor(private val commands: Map<String, String> = emptyMap(), private val cooldownMs: Long = 10_000) {
    private val lastUse = mutableMapOf<String, Long>()

    fun replyFor(m: ChatMessage): String? {
        if (!m.text.startsWith("!")) return null
        val name = m.text.drop(1).substringBefore(' ').lowercase()
        val reply = commands[name] ?: return null
        val key = "${m.platform}:$name"
        val last = lastUse[key]
        if (last != null && m.timestampMs - last < cooldownMs) return null
        lastUse[key] = m.timestampMs
        return reply
    }
}
