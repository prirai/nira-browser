package com.prirai.android.nira.webapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Network-side installability check that mirrors Mozilla's `installableManifest()`
 * (secure page, manifest present, `display` != browser, an any/maskable icon >= 192px).
 */
object PwaChecker {
    private const val USER_AGENT =
        "Mozilla/5.0 (Android 14; Mobile; rv:140.0) Gecko/140.0 Firefox/140.0"
    private const val MIN_ICON_SIZE = 192
    private const val MAX_BYTES = 1_500_000

    sealed class Result {
        data class Installable(val iconUrl: String?, val name: String? = null) : Result()
        data class NotInstallable(val reason: String) : Result()

        /** Network failure: nothing can be concluded, so the site stays a "maybe". */
        data object Inconclusive : Result()
    }

    private val linkTag = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val attr = { name: String ->
        Regex("\\b$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE)
    }

    fun check(pageUrl: String): Result {
        val page = try {
            fetch(pageUrl)
        } catch (_: Exception) {
            return Result.Inconclusive
        }
        if (page.code !in 200..299) return Result.NotInstallable("HTTP ${page.code}")
        if (!page.finalUrl.startsWith("https://")) return Result.NotInstallable("Not HTTPS")

        val manifestHref = linkTag.findAll(page.body).firstNotNullOfOrNull { tag ->
            val text = tag.value
            val rel = attr("rel").find(text)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
            if (rel?.split(' ')?.any { it.equals("manifest", true) } == true) {
                attr("href").find(text)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
            } else {
                null
            }
        } ?: return Result.NotInstallable("No manifest link")

        val manifestUrl = try {
            URL(URL(page.finalUrl), htmlUnescape(manifestHref)).toString()
        } catch (_: Exception) {
            return Result.NotInstallable("Bad manifest URL")
        }
        val manifestFetch = try {
            fetch(manifestUrl)
        } catch (_: Exception) {
            return Result.Inconclusive
        }
        if (manifestFetch.code !in 200..299) return Result.NotInstallable("Manifest HTTP ${manifestFetch.code}")

        val json = try {
            JSONObject(manifestFetch.body)
        } catch (_: Exception) {
            return Result.NotInstallable("Invalid manifest")
        }
        val display = json.optString("display", "browser").lowercase()
        if (display == "browser") return Result.NotInstallable("display: browser")

        var best: Pair<Int, String>? = null
        val icons = json.optJSONArray("icons")
        for (i in 0 until (icons?.length() ?: 0)) {
            val icon = icons!!.optJSONObject(i) ?: continue
            val purposes = icon.optString("purpose", "any").lowercase().split(' ')
            if (purposes.none { it == "any" || it == "maskable" }) continue
            val src = icon.optString("src").takeIf { it.isNotBlank() } ?: continue
            val size = icon.optString("sizes").split(' ').maxOfOrNull { s ->
                s.lowercase().split('x').mapNotNull { it.toIntOrNull() }.minOrNull() ?: 0
            } ?: 0
            if (size >= MIN_ICON_SIZE && (best == null || size > best.first)) {
                best = size to src
            }
        }
        val iconSrc = best?.second ?: return Result.NotInstallable("No icon >= ${MIN_ICON_SIZE}px")
        val iconUrl = runCatching { URL(URL(manifestUrl), iconSrc).toString() }.getOrNull()
        return Result.Installable(iconUrl, json.optString("name").ifBlank { json.optString("short_name") }.ifBlank { null })
    }

    private class Fetched(val code: Int, val finalUrl: String, val body: String)

    private fun fetch(url: String): Fetched {
        var current = url
        repeat(6) {
            val conn = URL(current).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 8000
                conn.readTimeout = 10000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept-Language", "en")
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return Fetched(code, current, "")
                    current = URL(URL(current), loc).toString()
                    return@repeat
                }
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val body = stream?.use { s ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (out.size() < MAX_BYTES) {
                        val n = s.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                    out.toString(Charsets.UTF_8.name())
                }.orEmpty()
                return Fetched(code, current, body)
            } finally {
                conn.disconnect()
            }
        }
        return Fetched(310, current, "")
    }

    private fun htmlUnescape(s: String) = s.replace("&amp;", "&")
}

/**
 * Ground-truth check: loads the page in a throwaway private Gecko session and applies the exact
 * rule behind the menu's "Install Web App" item to the manifest Gecko reports. This catches
 * sites whose manifest link is injected by JavaScript (e.g. Telegram Web).
 */
object PwaGeckoVerifier {
    private const val LOAD_TIMEOUT_MS = 25_000L
    private const val GRACE_AFTER_LOAD_MS = 4_000L

    suspend fun verify(engine: mozilla.components.concept.engine.Engine, url: String): PwaChecker.Result =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            val outcome = kotlinx.coroutines.CompletableDeferred<PwaChecker.Result>()
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val session = engine.createSession(private = true)
            var secure = false
            val giveUp = Runnable {
                outcome.complete(PwaChecker.Result.NotInstallable("No manifest after page load"))
            }
            val observer = object : mozilla.components.concept.engine.EngineSession.Observer {
                override fun onLocationChange(url: String, hasUserGesture: Boolean) {
                    secure = url.startsWith("https://")
                }

                override fun onLoadingStateChange(loading: Boolean) {
                    if (!loading) handler.postDelayed(giveUp, GRACE_AFTER_LOAD_MS)
                }

                override fun onWebAppManifestLoaded(
                    manifest: mozilla.components.concept.engine.manifest.WebAppManifest
                ) {
                    val result = when {
                        !secure -> PwaChecker.Result.NotInstallable("Not HTTPS")
                        manifest.display ==
                            mozilla.components.concept.engine.manifest.WebAppManifest.DisplayMode.BROWSER ->
                            PwaChecker.Result.NotInstallable("display: browser")
                        bestIcon(manifest, 192) == null ->
                            PwaChecker.Result.NotInstallable("No icon >= 192px")
                        else -> PwaChecker.Result.Installable(
                            bestIcon(manifest, 192),
                            (manifest.name ?: manifest.shortName)?.takeIf { it.isNotBlank() }
                        )
                    }
                    outcome.complete(result)
                }
            }
            try {
                session.register(observer)
                handler.postDelayed(giveUp, LOAD_TIMEOUT_MS)
                session.loadUrl(url)
                outcome.await()
            } finally {
                handler.removeCallbacks(giveUp)
                session.unregister(observer)
                session.close()
            }
        }

    private fun bestIcon(
        manifest: mozilla.components.concept.engine.manifest.WebAppManifest,
        minSize: Int,
    ): String? =
        manifest.icons
            .filter {
                mozilla.components.concept.engine.manifest.WebAppManifest.Icon.Purpose.ANY in it.purpose ||
                    mozilla.components.concept.engine.manifest.WebAppManifest.Icon.Purpose.MASKABLE in it.purpose
            }
            .filter { icon -> (icon.sizes.maxOfOrNull { it.minLength } ?: 0) >= minSize }
            .maxByOrNull { icon -> icon.sizes.maxOfOrNull { it.minLength } ?: 0 }
            ?.src
}

/** Small in-memory bitmap loader for suggestion icons (Hermit / manifest icon URLs). */
object PwaIconFetcher {
    private val cache = LruCache<String, Bitmap>(150)
    private var diskDir: java.io.File? = null

    /** Enables the on-disk cache so icons survive process restarts. */
    fun init(context: android.content.Context) {
        if (diskDir == null) {
            diskDir = java.io.File(context.applicationContext.cacheDir, "pwa_icons").apply { mkdirs() }
        }
    }

    private fun diskFile(key: String) = diskDir?.let { java.io.File(it, "${key.hashCode().toUInt()}_${key.length}.png") }

    private fun readDisk(key: String): Bitmap? = diskFile(key)?.takeIf { it.exists() }?.let {
        BitmapFactory.decodeFile(it.path)?.also { bmp -> cache.put(key, bmp) }
    }

    private fun writeDisk(key: String, bmp: Bitmap) {
        runCatching {
            diskFile(key)?.outputStream()?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    fun cached(url: String): Bitmap? = cache.get(url) ?: readDisk(url)

    /** [force] skips the caches so a periodic refresh actually re-downloads. */
    fun load(url: String, force: Boolean = false): Bitmap? {
        if (!force) cached(url)?.let { return it }
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android 14; Mobile)")
            val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
            conn.disconnect()
            bmp?.let {
                val scaled = if (it.width > 192) Bitmap.createScaledBitmap(it, 192, 192, true) else it
                cache.put(url, scaled)
                writeDisk(url, scaled)
                scaled
            }
        } catch (_: Exception) {
            null
        }
    }

    // Finds an icon for sites without a bundled one: HTML icon links, then /favicon.ico, then Google's service.
    fun discover(pageUrl: String, force: Boolean = false): Bitmap? {
        if (!force) cached(pageUrl)?.let { return it }
        val base = try { URL(pageUrl) } catch (_: Exception) { return null }
        val candidates = mutableListOf<String>()
        try {
            val conn = base.openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android 14; Mobile)")
            val html = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8).take(200_000) }
            conn.disconnect()
            val links = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html).map { it.value }
            val icons = links.filter { Regex("rel=[\"']?[^\"'>]*icon", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                .mapNotNull { Regex("href=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
                .map { it.replace("&amp;", "&") }
                .sortedByDescending { it.contains("apple-touch", true) || it.contains("192") || it.contains("180") }
            icons.forEach { runCatching { candidates += URL(base, it).toString() } }
        } catch (_: Exception) {
        }
        candidates += "${base.protocol}://${base.host}/favicon.ico"
        candidates += "https://www.google.com/s2/favicons?sz=128&domain=${base.host}"
        candidates.forEach { c -> load(c, force)?.let { cache.put(pageUrl, it); writeDisk(pageUrl, it); return it } }
        return null
    }
}
