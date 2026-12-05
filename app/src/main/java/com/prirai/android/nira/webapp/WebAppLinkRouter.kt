package com.prirai.android.nira.webapp

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import com.prirai.android.nira.ext.components
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.net.URI

/**
 * Maps http(s) URLs to installed web apps so links can open in the app window instead of a
 * browser tab. Keeps a synchronous snapshot because it is queried from the engine's request
 * interceptor, which can't wait on Room.
 */
object WebAppLinkRouter {
    @Volatile
    private var apps: List<WebAppEntity> = emptyList()

    @Volatile
    private var loaded = false

    fun start(context: Context, scope: CoroutineScope) {
        val manager = context.applicationContext.components.webAppManager
        scope.launch(Dispatchers.IO) {
            manager.getAllWebApps().collect {
                apps = it
                loaded = true
            }
        }
    }

    /** PWAs match on host (ignoring `www.`); custom apps only match pages under their saved URL. */
    fun match(context: Context, url: String): WebAppEntity? {
        val uri = parse(url) ?: return null
        if (!loaded) {
            // Early in a cold start the snapshot may not be populated yet.
            apps = runBlocking(Dispatchers.IO) {
                context.applicationContext.components.webAppManager.getAllWebApps().first()
            }
            loaded = true
        }
        val host = normalizedHost(uri) ?: return null
        return apps.firstOrNull { app ->
            if (!app.isEnabled) return@firstOrNull false
            val appUri = parse(app.url) ?: return@firstOrNull false
            if (normalizedHost(appUri) != host) return@firstOrNull false
            app.appType != WebAppEntity.TYPE_CUSTOM || url.startsWith(app.url.trimEnd('/'))
        }
    }

    /** Like [match], but yields to an installed app that has verified the link (that app wins). */
    fun matchUnclaimed(context: Context, url: String): WebAppEntity? {
        val app = match(context, url) ?: return null
        val claimed = try {
            context.applicationContext.components.appLinksUseCases.interceptedAppLinkRedirect(url).hasExternalApp()
        } catch (_: Exception) {
            false
        }
        return app.takeIf { !claimed }
    }

    fun launch(context: Context, app: WebAppEntity, url: String) {
        context.startActivity(
            Intent(context, WebAppActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = app.url.toUri()
                putExtra(WebAppActivity.EXTRA_WEB_APP_URL, url)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            },
        )
    }

    private fun parse(url: String): URI? = try {
        URI(url).takeIf { it.scheme == "http" || it.scheme == "https" }
    } catch (_: Exception) {
        null
    }

    private fun normalizedHost(uri: URI) = uri.host?.lowercase()?.removePrefix("www.")
}
