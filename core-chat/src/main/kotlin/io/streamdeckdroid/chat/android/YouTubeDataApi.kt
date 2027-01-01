package io.streamdeckdroid.chat.android

import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.chat.ChatMessage
import io.streamdeckdroid.chat.YouTubeChatApi
import io.streamdeckdroid.chat.YouTubePage
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Lectura con clave de API (YouTube Data API v3). No permite enviar. */
class YouTubeDataApi(private val apiKey: String) : YouTubeChatApi {
    private val client = OkHttpClient()

    suspend fun liveChatId(videoId: String): String {
        val json = get("videos", "part" to "liveStreamingDetails", "id" to videoId)
        return json.getJSONArray("items").optJSONObject(0)
            ?.optJSONObject("liveStreamingDetails")?.optString("activeLiveChatId")?.ifEmpty { null }
            ?: throw IOException("Ese video no está en directo")
    }

    override suspend fun list(liveChatId: String, pageToken: String?): YouTubePage {
        val params = mutableListOf("liveChatId" to liveChatId, "part" to "snippet,authorDetails")
        if (pageToken != null) params += "pageToken" to pageToken
        val json = get("liveChat/messages", *params.toTypedArray())
        val items = json.getJSONArray("items")
        val messages = (0 until items.length()).mapNotNull { i ->
            val item = items.getJSONObject(i)
            val snippet = item.getJSONObject("snippet")
            val author = item.optJSONObject("authorDetails") ?: return@mapNotNull null
            val text = snippet.optString("displayMessage")
            if (text.isEmpty()) return@mapNotNull null
            ChatMessage(
                id = item.getString("id"),
                platform = Platform.YOUTUBE,
                author = author.getString("displayName"),
                text = text,
                timestampMs = System.currentTimeMillis(),
                isModerator = author.optBoolean("isChatModerator"),
                isOwner = author.optBoolean("isChatOwner"),
            )
        }
        return YouTubePage(messages, json.optString("nextPageToken").ifEmpty { null }, json.optLong("pollingIntervalMillis", 10_000))
    }

    override suspend fun insert(liveChatId: String, text: String) = throw UnsupportedOperationException("Solo lectura")

    private suspend fun get(path: String, vararg params: Pair<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val url = "https://www.googleapis.com/youtube/v3/$path".toHttpUrl().newBuilder()
        params.forEach { (k, v) -> url.addQueryParameter(k, v) }
        // La clave va en cabecera para que no aparezca en URLs ni en errores.
        val request = Request.Builder().url(url.build()).header("X-Goog-Api-Key", apiKey).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("YouTube respondió ${response.code}")
            JSONObject(response.body!!.string())
        }
    }
}
