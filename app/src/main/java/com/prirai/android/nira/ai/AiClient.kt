package com.prirai.android.nira.ai

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.json.JSONArray
import org.json.JSONObject

class AiException(message: String) : Exception(message)

/** Streams completions from any OpenAI-compatible `/chat/completions` endpoint (OpenAI, OpenRouter, Ollama, ...). */
object AiClient {
    private const val MAX_PAGE_CHARS = 24000

    fun summarize(prefs: AiPreferences, title: String, url: String, text: String): Flow<String> {
        val system = "You summarize web pages. Reply in the page's language with a one-sentence overview " +
            "followed by 3-6 concise bullet points. Do not invent facts."
        val user = "Title: $title\nURL: $url\n\n${text.take(MAX_PAGE_CHARS)}"
        return stream(prefs, system, user)
    }

    fun stream(prefs: AiPreferences, system: String, user: String): Flow<String> = flow {
        val base = prefs.endpoint.trimEnd('/')
        val endpoint = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val body = JSONObject()
            .put("model", prefs.model)
            .put("stream", true)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "text/event-stream")
            if (prefs.apiKey.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer ${prefs.apiKey}")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) {
                val detail = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val message = runCatching { JSONObject(detail).getJSONObject("error").getString("message") }.getOrNull()
                throw AiException(message ?: "HTTP ${conn.responseCode}")
            }
            conn.inputStream.bufferedReader().use { reader ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val delta = runCatching {
                        JSONObject(data).getJSONArray("choices").getJSONObject(0)
                            .optJSONObject("delta")?.optString("content").orEmpty()
                    }.getOrDefault("")
                    if (delta.isNotEmpty()) emit(delta)
                }
            }
        } finally {
            conn.disconnect()
        }
    }.flowOn(Dispatchers.IO)
}
