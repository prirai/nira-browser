package com.prirai.android.nira.ai

import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.webextension.MessageHandler
import mozilla.components.concept.engine.webextension.Port
import mozilla.components.concept.engine.webextension.WebExtension
import org.json.JSONObject

data class PageText(val title: String, val text: String)

/**
 * Talks to the built-in `nira-ai` extension, which caches the readable text of recently
 * loaded pages and hands it over on request through a native-messaging port.
 */
object PageTextBridge {
    private const val TAG = "NiraAi"
    private const val ID = "nira-ai@prirai.android.nira"
    private const val URL = "resource://android/assets/extensions/nira-ai/"
    private const val PORT_NAME = "nira.ai.page"

    @Volatile private var port: Port? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<PageText?>>()

    fun install(engine: Engine) {
        engine.installBuiltInWebExtension(
            id = ID,
            url = URL,
            onSuccess = { ext -> attach(ext) },
            onError = { e -> Log.w(TAG, "page-text extension install failed", e) },
        )
    }

    private fun attach(extension: WebExtension) {
        extension.registerBackgroundMessageHandler(
            PORT_NAME,
            object : MessageHandler {
                override fun onPortConnected(port: Port) {
                    this@PageTextBridge.port = port
                }

                override fun onPortMessage(message: Any, port: Port) {
                    val json = message as? JSONObject ?: return
                    if (json.optString("type") != "page") return
                    val result = if (json.isNull("text")) null else PageText(json.optString("title"), json.getString("text"))
                    pending.remove(json.optString("id"))?.complete(result)
                }

                override fun onPortDisconnected(port: Port) {
                    if (this@PageTextBridge.port === port) this@PageTextBridge.port = null
                }
            },
        )
    }

    /** Readable text of the page at [url], or null if the extension has not seen it. */
    suspend fun pageText(url: String): PageText? {
        val p = port ?: return null
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<PageText?>()
        pending[id] = deferred
        withContext(Dispatchers.Main) {
            p.postMessage(JSONObject().put("type", "get").put("id", id).put("url", url))
        }
        val result = withTimeoutOrNull(3000) { deferred.await() }
        pending.remove(id)
        return result
    }
}
