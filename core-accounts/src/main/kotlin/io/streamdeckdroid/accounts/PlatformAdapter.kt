package io.streamdeckdroid.accounts

/** Reglas de cada plataforma. Añadir una plataforma = añadir un adaptador. */
interface PlatformAdapter {
    val platform: Platform
    /** URL sugerida; null si el usuario debe copiarla de su panel. */
    val defaultServerUrl: String?
    /** Tope conservador de vídeo en kbps. Comprueba los límites vigentes de cada servicio. */
    val maxVideoKbps: Int
}

object PlatformAdapters {
    private fun adapter(p: Platform, url: String?, kbps: Int) = object : PlatformAdapter {
        override val platform = p
        override val defaultServerUrl = url
        override val maxVideoKbps = kbps
    }

    private val all = listOf(
        adapter(Platform.TWITCH, "rtmps://live.twitch.tv:443/app", 6000),
        adapter(Platform.YOUTUBE, "rtmps://a.rtmps.youtube.com:443/live2", 9000),
        adapter(Platform.KICK, null, 8000),
        adapter(Platform.TIKTOK, null, 4000),
        adapter(Platform.GENERIC, null, 12000),
    ).associateBy { it.platform }

    fun of(platform: Platform): PlatformAdapter = all.getValue(platform)
}

object IngestUrl {
    fun protocolOf(url: String): Protocol? = when (url.substringBefore("://", "").lowercase()) {
        "rtmp" -> Protocol.RTMP
        "rtmps" -> Protocol.RTMPS
        "srt" -> Protocol.SRT
        else -> null
    }

    /** RTMP: servidor/clave. SRT: la clave viaja como streamid en la ruta (formato de RootEncoder). */
    fun build(destination: Destination): String {
        var base = destination.serverUrl.trim().trimEnd('/')
        val authority = base.substringAfter("://")
        if (base.startsWith("rtmps://", true) && '/' !in authority && authority.substringBefore(':').endsWith(".live-video.net")) {
            base = "rtmps://${authority.substringBefore(':')}:443/app"
        }
        val key = destination.streamKey.trim().trimStart('/')
        return if (key.isEmpty()) base else "$base/$key"
    }

    /** Devuelve el motivo del error, o null si el destino es válido. */
    fun validate(d: Destination): String? {
        val protocol = protocolOf(d.serverUrl.trim()) ?: return "La URL debe empezar por rtmp://, rtmps:// o srt://"
        val authority = d.serverUrl.trim().substringAfter("://").substringBefore('/')
        return when {
            d.name.isBlank() -> "Falta el nombre"
            authority.isBlank() -> "Falta el servidor"
            protocol == Protocol.SRT && !authority.contains(':') -> "SRT necesita puerto (host:puerto)"
            protocol != Protocol.SRT && d.streamKey.isBlank() -> "Falta la clave de emisión"
            else -> null
        }
    }
}
