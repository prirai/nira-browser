package com.prirai.android.nira.feeds

import android.content.Context
import androidx.core.content.edit
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Subscriptions, kept as JSON in SharedPreferences (like profiles), plus feed fetching. */
class FeedStore private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("nira_feeds", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<FeedSubscription> {
        val arr = runCatching { JSONArray(prefs.getString("subs", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            FeedSubscription(
                url = o.getString("url"),
                title = o.optString("title"),
                seenIds = o.optJSONArray("seen")?.let { s -> (0 until s.length()).map(s::getString) }.orEmpty(),
                lastChecked = o.optLong("checked"),
                notify = o.optBoolean("notify", true),
            )
        }
    }

    @Synchronized
    fun save(list: List<FeedSubscription>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("url", it.url).put("title", it.title).put("checked", it.lastChecked)
                    .put("notify", it.notify).put("seen", JSONArray(it.seenIds.takeLast(MAX_SEEN))),
            )
        }
        prefs.edit { putString("subs", arr.toString()) }
        FeedWorker.sync(context)
    }

    fun remove(url: String) = save(all().filterNot { it.url == url })

    fun setNotify(url: String, notify: Boolean) = save(all().map { if (it.url == url) it.copy(notify = notify) else it })

    /**
     * Subscribes to [url]. Current items are marked as seen so only future posts notify.
     * Returns the subscription, or null if the URL isn't a readable feed.
     */
    suspend fun subscribe(url: String): FeedSubscription? {
        val feed = fetchFeed(url) ?: return null
        val sub = FeedSubscription(
            url = url,
            title = feed.title.ifBlank { runCatching { URL(url).host }.getOrDefault(url) },
            seenIds = feed.items.map { it.id },
            lastChecked = System.currentTimeMillis(),
        )
        save(all().filterNot { it.url == url } + sub)
        return sub
    }

    suspend fun fetchFeed(url: String): ParsedFeed? =
        fetchText(url)?.let { FeedParser.parse(it, url) }

    /** Feeds advertised by the page at [pageUrl], or [pageUrl] itself when it is a feed. */
    suspend fun discover(pageUrl: String): List<FeedLink> {
        val body = fetchText(pageUrl) ?: return emptyList()
        if (FeedParser.looksLikeFeed(body)) return listOf(FeedLink(pageUrl, ""))
        return FeedParser.discover(body, pageUrl)
    }

    private suspend fun fetchText(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) Nira")
                conn.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/json, text/html;q=0.8, */*;q=0.5")
                if (conn.responseCode !in 200..299) return@runCatching null
                conn.inputStream.use { input ->
                    val buf = ByteArray(MAX_BYTES)
                    var n = 0
                    while (n < MAX_BYTES) {
                        val r = input.read(buf, n, MAX_BYTES - n)
                        if (r < 0) break
                        n += r
                    }
                    String(buf, 0, n, Charsets.UTF_8)
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    companion object {
        private const val MAX_SEEN = 300
        private const val MAX_BYTES = 2_000_000

        @Volatile private var instance: FeedStore? = null

        fun getInstance(context: Context): FeedStore =
            instance ?: synchronized(this) {
                instance ?: FeedStore(context.applicationContext).also { instance = it }
            }
    }
}
