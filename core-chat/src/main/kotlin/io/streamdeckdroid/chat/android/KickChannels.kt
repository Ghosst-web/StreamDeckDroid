package io.streamdeckdroid.chat.android

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Busca el número de sala de chat de un canal. Kick puede bloquear la consulta; hay campo manual. */
object KickChannels {
    private val client = OkHttpClient()

    suspend fun chatroomId(user: String): Long = withContext(Dispatchers.IO) {
        val slug = user.trim().removePrefix("@").lowercase()
        listOf(slug, slug.replace('_', '-')).distinct().firstNotNullOfOrNull { lookup(it) }
            ?: throw IOException("No se encontró la sala de chat de Kick")
    }

    private fun lookup(slug: String): Long? {
        val request = Request.Builder().url("https://kick.com/api/v2/channels/$slug")
            .header("Accept", "application/json").build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            runCatching { JSONObject(response.body!!.string()).getJSONObject("chatroom").getLong("id") }.getOrNull()
        }
    }
}
