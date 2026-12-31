package io.streamdeckdroid.accounts

enum class Platform(val label: String) { TWITCH("Twitch"), YOUTUBE("YouTube"), KICK("Kick"), TIKTOK("TikTok"), GENERIC("RTMP/SRT") }

enum class Protocol { RTMP, RTMPS, SRT }

/** Un destino de emisión. La clave nunca aparece en toString() para no filtrarse en logs. */
data class Destination(
    val id: String,
    val name: String,
    val platform: Platform,
    val serverUrl: String,
    val streamKey: String,
    val enabled: Boolean = true,
) {
    override fun toString() = "Destination(id=$id, name=$name, platform=$platform, enabled=$enabled)"
}
