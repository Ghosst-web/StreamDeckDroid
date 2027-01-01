package io.streamdeckdroid.chat

import io.streamdeckdroid.accounts.Platform
import kotlinx.coroutines.flow.Flow

data class ChatMessage(
    val id: String,
    val platform: Platform,
    val author: String,
    val text: String,
    val timestampMs: Long,
    val colorArgb: Int? = null,
    val isModerator: Boolean = false,
    val isOwner: Boolean = false,
)

sealed interface ChatEvent {
    /** El canal quedó conectado, aunque todavía no haya mensajes. */
    data object Connected : ChatEvent
    data class Message(val message: ChatMessage) : ChatEvent
    data class Deleted(val platform: Platform, val messageId: String) : ChatEvent
}

/** Un conector por plataforma. [events] termina o falla al perder la conexión; el agregador reintenta. */
interface ChatConnector {
    val platform: Platform
    val canSend: Boolean
    /** Nombre para mostrar el estado de cada canal. */
    val name: String get() = platform.label
    fun events(): Flow<ChatEvent>
    suspend fun send(text: String)
}

/** Ajustes del chat incrustado en el directo. */
data class OverlayStyle(
    val maxMessages: Int = 6,
    val opacity: Float = 0.75f,
    val autoHideMs: Long = 15_000,
    val darkTheme: Boolean = true,
    val textSize: Float = 14f,
)

/** Contrato entre la UI y el renderizador del overlay (implementado en feature-overlays). */
interface BurnInController {
    fun setEnabled(enabled: Boolean)
    fun setStyle(style: OverlayStyle)
}
