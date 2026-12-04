package com.prirai.android.nira.webapp

import android.content.Context
import com.prirai.android.nira.ext.components
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/** Re-fetches and replaces the saved icon of every installed web app. */
object WebAppIconRefresher {
    suspend fun refreshAll(context: Context) = withContext(Dispatchers.IO) {
        PwaIconFetcher.init(context)
        val components = context.applicationContext.components
        val manager = components.webAppManager
        manager.getAllWebApps().first().forEach { app ->
            runCatching {
                val fresh = components.pwaSuggestionManager.iconUrlFor(app.url)?.let { PwaIconFetcher.load(it, force = true) }
                    ?: PwaIconFetcher.discover(app.url, force = true)
                if (fresh != null) {
                    val old = app.iconUrl
                    manager.updateWebAppIcon(app.id, fresh)
                    old?.let { File(it).delete() }
                }
            }
        }
    }
}
