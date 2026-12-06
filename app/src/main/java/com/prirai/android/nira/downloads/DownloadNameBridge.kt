package com.prirai.android.nira.downloads

import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.webextension.MessageHandler
import mozilla.components.concept.engine.webextension.WebExtension
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Talks to the built-in `nira-dl-names` extension, which reports the file name a page requests
 * with `<a download>`. Gecko drops that name for blob: URLs, so it is remembered here by URL.
 */
object DownloadNameBridge {
    private const val TAG = "NiraDLNames"
    private const val ID = "nira-dl-names@prirai.android.nira"
    private const val URL = "resource://android/assets/extensions/nira-dl-names/"
    private const val NATIVE_APP = "nira.dlnames"
    private const val MAX_ENTRIES = 64

    private val names = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > MAX_ENTRIES
    }

    fun install(engine: Engine) {
        engine.installBuiltInWebExtension(
            id = ID,
            url = URL,
            onSuccess = { ext -> attach(ext) },
            onError = { e -> Log.w(TAG, "install failed", e) },
        )
    }

    private fun attach(extension: WebExtension) {
        extension.registerBackgroundMessageHandler(
            NATIVE_APP,
            object : MessageHandler {
                override fun onMessage(message: Any, source: mozilla.components.concept.engine.EngineSession?): Any? {
                    val json = message as? JSONObject ?: return "ignored"
                    val url = json.optString("url")
                    val name = json.optString("name")
                    if (url.isNotEmpty() && name.isNotEmpty()) synchronized(names) { names[url] = name }
                    return "ok"
                }
            },
        )
    }

    /** The name the page requested for [url], waiting briefly for the extension's report. */
    fun nameForBlocking(url: String): String? = runBlocking {
        repeat(6) {
            synchronized(names) { names[url] }?.let { return@runBlocking it }
            delay(100)
        }
        null
    }
}
