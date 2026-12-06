package com.prirai.android.nira.downloads

import android.content.Context
import android.util.Log
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import com.prirai.android.nira.ext.components
import mozilla.components.browser.state.state.content.DownloadState
import mozilla.components.concept.fetch.MutableHeaders
import mozilla.components.concept.fetch.Request
import java.net.URLDecoder

/**
 * Picks a file name with a real extension. Gecko often hands over `application/octet-stream`
 * without a usable name, which the platform turns into `*.bin`; here the server's headers, the
 * URL and finally the file's magic bytes are consulted before settling for that.
 */
object DownloadFileNamer {

    private const val TAG = "DownloadFileNamer"
    private val GENERIC_MIME = setOf("application/octet-stream", "binary/octet-stream", "application/force-download")

    /** Issues a small ranged request, skipped on the main thread. */
    fun resolve(context: Context, download: DownloadState): DownloadState {
        val onMainThread = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        if (!onMainThread) {
            DownloadNameBridge.nameForBlocking(download.url)?.let { requested ->
                val safe = requested.substringAfterLast('/').substringAfterLast('\\').trim()
                if (safe.isNotEmpty()) {
                    // MediaStore appends an extension when the name's type differs from the MIME type,
                    // so a page-chosen name is kept verbatim by saving it as a generic binary.
                    val ext = extensionOf(safe)
                    val known = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                    val declared = download.contentType?.substringBefore(';')?.trim()?.lowercase()
                    return if (known != null && known == declared) {
                        download.copy(fileName = safe)
                    } else {
                        download.copy(fileName = safe, contentType = "application/octet-stream")
                    }
                }
            }
        }
        val current = download.fileName?.takeIf { it.isNotBlank() }
        val noExt = current == null || extensionOf(current) in setOf("", "bin")
        val randomStem = current != null && download.url.startsWith("blob:") && RANDOM_STEM.matches(stemOf(current))
        if (!noExt && !randomStem) return download

        var disposition: String? = null
        var mime = download.contentType?.substringBefore(';')?.trim()?.lowercase()
        var sniffed: String? = null

        val onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        if (!onMain && (download.url.startsWith("http://") || download.url.startsWith("https://"))) {
            try {
                val headers = MutableHeaders().apply { append("Range", "bytes=0-63") }
                val request = Request(
                    url = download.url,
                    headers = headers,
                    private = download.private,
                    referrerUrl = download.referrerUrl,
                )
                context.applicationContext.components.client.fetch(request).use { response ->
                    disposition = response.headers["Content-Disposition"]
                    response.headers["Content-Type"]?.substringBefore(';')?.trim()?.lowercase()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { mime = it }
                    val bytes = ByteArray(64)
                    val read = response.body.useStream { it.read(bytes) }
                    if (read > 0) sniffed = sniffExtension(bytes.copyOf(read))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Header probe failed for ${download.url}", t)
            }
        }

        val effectiveMime = mime?.takeIf { it !in GENERIC_MIME }
        if (!noExt) {
            val renamed = "${pageStem()}.${extensionOf(current!!)}"
            return download.copy(fileName = renamed)
        }
        val base = URLUtil.guessFileName(download.url, disposition, effectiveMime)
        val named = when {
            extensionOf(base) !in setOf("", "bin") && !RANDOM_STEM.matches(stemOf(base)) -> base
            else -> {
                var stem = (current ?: base).let { stemOf(it) }.ifBlank { "download" }
                if (RANDOM_STEM.matches(stem)) stem = pageStem()
                val ext = sniffed ?: effectiveMime?.let { extensionForMime(it) }
                if (ext != null) "$stem.$ext" else "$stem.${extensionOf(base).ifEmpty { "bin" }}"
            }
        }
        val clean = runCatching { URLDecoder.decode(named, "UTF-8") }.getOrDefault(named)
        return download.copy(fileName = clean, contentType = effectiveMime ?: download.contentType)
    }

    private val RANDOM_STEM = Regex("[0-9a-fA-F-]{20,}")

    private fun extensionForMime(mime: String): String? {
        MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { return it }
        return when {
            mime.endsWith("excalidraw+json") -> "excalidraw"
            mime.endsWith("+json") -> "json"
            mime.endsWith("+xml") -> "xml"
            else -> null
        }
    }

    private fun pageStem(): String = "download"

    private fun extensionOf(name: String) = name.substringAfterLast('.', "").lowercase()

    private fun stemOf(name: String) = if (name.contains('.')) name.substringBeforeLast('.') else name

    private fun sniffExtension(b: ByteArray): String? {
        fun starts(vararg v: Int) = b.size >= v.size && v.indices.all { (b[it].toInt() and 0xFF) == v[it] }
        return when {
            starts(0x50, 0x4B, 0x03, 0x04) -> "zip"
            starts(0xFF, 0xD8, 0xFF) -> "jpg"
            starts(0x89, 0x50, 0x4E, 0x47) -> "png"
            starts(0x47, 0x49, 0x46, 0x38) -> "gif"
            starts(0x25, 0x50, 0x44, 0x46) -> "pdf"
            starts(0x37, 0x7A, 0xBC, 0xAF) -> "7z"
            starts(0x52, 0x61, 0x72, 0x21) -> "rar"
            starts(0x1F, 0x8B) -> "gz"
            starts(0x52, 0x49, 0x46, 0x46) && b.size >= 12 && String(b, 8, 4) == "WEBP" -> "webp"
            b.size >= 12 && String(b, 4, 4) == "ftyp" -> "mp4"
            starts(0x49, 0x44, 0x33) || starts(0xFF, 0xFB) -> "mp3"
            else -> null
        }
    }
}
