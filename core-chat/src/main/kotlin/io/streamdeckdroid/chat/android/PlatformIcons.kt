package io.streamdeckdroid.chat.android

import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.chat.R

/** null = destino genérico, sin icono de plataforma. */
fun platformIcon(platform: Platform): Int? = when (platform) {
    Platform.TWITCH -> R.drawable.ic_twitch
    Platform.TIKTOK -> R.drawable.ic_tiktok
    Platform.KICK -> R.drawable.ic_kick
    Platform.YOUTUBE -> R.drawable.ic_youtube
    Platform.GENERIC -> null
}
