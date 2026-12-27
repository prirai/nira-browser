package com.prirai.android.nira.browser.tabs.compose

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mozilla.components.browser.state.state.TabSessionState
import com.prirai.android.nira.utils.FaviconLoader

/**
 * FaviconImage Composable
 *
 * Displays a favicon for a tab with automatic loading and caching.
 * Handles three sources of favicons in priority order:
 * 1. Tab's content.icon (from GeckoView)
 * 2. BrowserIcons component (Mozilla's icon loader)
 * 3. FaviconCache (local cache)
 * 4. Fallback icon (default globe icon)
 *
 * Features:
 * - Automatically loads favicon on composition
 * - Observes tab state changes for icon updates
 * - Uses coroutines for non-blocking loading
 * - Fallback to default icon if loading fails
 * - Optimized for Compose with remember and LaunchedEffect
 *
 * Usage:
 * ```kotlin
 * FaviconImage(
 *     tab = tabSessionState,
 *     size = 24.dp,
 *     modifier = Modifier
 * )
 * ```
 */

/**
 * Displays a favicon for a tab with automatic loading
 *
 * @param tab The tab session state
 * @param size Size of the favicon (default: 24.dp)
 * @param modifier Optional modifier
 */
@Composable
fun FaviconImage(
    tab: TabSessionState,
    size: Dp = 24.dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    
    // Use produceState instead of LaunchedEffect + remember to handle lifecycle properly
    val faviconBitmap by produceState<Bitmap?>(initialValue = tab.content.icon ?: FaviconLoader.getFromMemorySync(context, tab.content.url), tab.id, tab.content.icon, tab.content.url) {
        value = loadFavicon(tab, context)
    }

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        if (faviconBitmap != null) {
            ThemedFavicon(faviconBitmap!!, size)
        } else {
            // Fallback icon
            Icon(
                imageVector = Icons.Default.Language,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size)
            )
        }
    }
}

/**
 * Load favicon from multiple sources
 */
private suspend fun loadFavicon(tab: TabSessionState, context: android.content.Context): Bitmap? {
    return try {
        withContext(Dispatchers.IO) {
            // Priority 1: Tab's existing icon (from GeckoView)
            tab.content.icon?.let { return@withContext it }

            // Priority 2: our own persisted copy of a previously seen real icon
            FaviconLoader.loadFavicon(context, tab.content.url)
        }
    } catch (e: Exception) {
        // Only log actual errors, not cancellations
        if (e !is kotlinx.coroutines.CancellationException) {
            android.util.Log.e("FaviconImage", "Error loading favicon for ${tab.content.url}", e)
        }
        null
    }
}

/**
 * Variant that takes a URL instead of a TabSessionState
 * Useful for bookmarks, history, etc.
 */
@Composable
fun FaviconImageFromUrl(
    url: String,
    title: String = "",
    size: Dp = 24.dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    
    // Use produceState for proper lifecycle handling
    val faviconBitmap by produceState<Bitmap?>(initialValue = FaviconLoader.getFromMemorySync(context, url), url) {
        value = loadFaviconFromUrl(url, context)
    }

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        if (faviconBitmap != null) {
            ThemedFavicon(faviconBitmap!!, size)
        } else {
            Icon(
                imageVector = Icons.Default.Language,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size)
            )
        }
    }
}

/**
 * Load favicon from URL only (no TabSessionState)
 */
private suspend fun loadFaviconFromUrl(url: String, context: android.content.Context): Bitmap? {
    return try {
        withContext(Dispatchers.IO) {
            FaviconLoader.loadFavicon(context, url)
        }
    } catch (e: Exception) {
        // Only log actual errors, not cancellations
        if (e !is kotlinx.coroutines.CancellationException) {
            android.util.Log.e("FaviconImage", "Error loading favicon from URL: $url", e)
        }
        null
    }
}



/**
 * Draws [bitmap], recolouring it with the content colour when it is a single dark (or light)
 * silhouette that would vanish against the current theme (e.g. GitHub's black mark in dark mode).
 */
@Composable
private fun ThemedFavicon(bitmap: Bitmap, size: Dp) {
    val surfaceIsDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val tone by produceState(0, bitmap) { value = withContext(Dispatchers.Default) { silhouetteTone(bitmap) } }
    val needsTint = (tone < 0 && surfaceIsDark) || (tone > 0 && !surfaceIsDark)
    Image(
        bitmap = remember(bitmap) { bitmap.asImageBitmap() },
        contentDescription = null,
        colorFilter = if (needsTint) ColorFilter.tint(MaterialTheme.colorScheme.onSurface) else null,
        modifier = Modifier.size(size)
    )
}

private val toneCache = java.util.WeakHashMap<Bitmap, Int>()

/** -1 when every visible pixel is near black, 1 when near white, 0 otherwise. */
private fun silhouetteTone(bitmap: Bitmap): Int {
    synchronized(toneCache) { toneCache[bitmap]?.let { return it } }
    val w = bitmap.width.coerceAtMost(32)
    val h = bitmap.height.coerceAtMost(32)
    val small = if (w == bitmap.width && h == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
    val px = IntArray(w * h)
    small.getPixels(px, 0, w, 0, 0, w, h)
    var visible = 0
    var dark = 0
    var light = 0
    for (c in px) {
        if ((c ushr 24) < 96) continue
        visible++
        val lum = (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) / 255f
        if (lum < 0.2f) dark++ else if (lum > 0.85f) light++
    }
    val tone = when {
        visible < 8 -> 0
        dark >= visible * 0.95 -> -1
        light >= visible * 0.95 -> 1
        else -> 0
    }
    synchronized(toneCache) { toneCache[bitmap] = tone }
    return tone
}
