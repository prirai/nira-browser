package com.prirai.android.nira.backup

import android.content.Context
import android.util.Base64
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.webapp.PwaSuggestionManager
import com.prirai.android.nira.webapp.WebAppEntity
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Web apps as JSON. Every entry carries a `tag`: `installed` for apps on this device (with a
 * `type` of PWA or custom app) and `imported` for sites added to Discover by importing URLs.
 */
object WebAppBackup {
    const val TAG_INSTALLED = "installed"
    const val TAG_IMPORTED = "imported"

    class Result(val installed: Int, val skipped: Int, val imported: Int)

    suspend fun export(context: Context): String {
        val components = context.components
        val installed = JSONArray()
        for (app in components.webAppManager.getAllWebApps().first()) {
            installed.put(JSONObject().apply {
                put("tag", TAG_INSTALLED)
                put("type", app.appType)
                put("id", app.id)
                put("url", app.url)
                put("name", app.name)
                put("manifestUrl", app.manifestUrl)
                put("themeColor", app.themeColor)
                put("backgroundColor", app.backgroundColor)
                put("profileId", app.profileId)
                put("enabled", app.isEnabled)
                put("installDate", app.installDate)
                put("launchCount", app.launchCount)
                app.iconUrl?.let { path ->
                    File(path).takeIf { it.isFile }?.let {
                        put("icon", Base64.encodeToString(it.readBytes(), Base64.NO_WRAP))
                    }
                }
            })
        }
        val imported = JSONArray()
        for (site in components.pwaSuggestionManager.importedSnapshot()) {
            imported.put(JSONObject().apply {
                put("tag", TAG_IMPORTED)
                put("url", site.url)
                put("name", site.name)
                put("icon", site.iconUrl ?: "")
            })
        }
        return JSONObject().apply {
            put("format", "nira-webapps")
            put("version", 1)
            put("installed", installed)
            put("imported", imported)
        }.toString(2)
    }

    suspend fun import(context: Context, content: String): Result {
        val root = JSONObject(content)
        require(root.optString("format") == "nira-webapps") { "Not a Nira web apps file" }
        val manager = context.components.webAppManager
        val profiles = ProfileManager.getInstance(context).getAllProfiles().map { it.id }.toSet()

        var installed = 0
        var skipped = 0
        val apps = root.optJSONArray("installed") ?: JSONArray()
        for (i in 0 until apps.length()) {
            val o = apps.getJSONObject(i)
            val url = o.optString("url")
            val profileId = o.optString("profileId", "default").takeIf { it in profiles } ?: "default"
            if (url.isEmpty() || manager.getWebAppById(o.optString("id")) != null ||
                manager.getWebAppByUrlAndProfile(url, profileId) != null
            ) {
                skipped++
                continue
            }
            val icon = o.optString("icon").takeIf { it.isNotEmpty() }
                ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
                ?.let(manager::saveIconBytes)
            manager.restoreWebApp(
                WebAppEntity(
                    id = o.optString("id").ifEmpty { java.util.UUID.randomUUID().toString() },
                    url = url,
                    name = o.optString("name", url),
                    manifestUrl = o.optString("manifestUrl").takeIf { it.isNotEmpty() && it != "null" },
                    iconUrl = icon,
                    themeColor = o.optString("themeColor").takeIf { it.isNotEmpty() && it != "null" },
                    backgroundColor = o.optString("backgroundColor").takeIf { it.isNotEmpty() && it != "null" },
                    installDate = o.optLong("installDate", System.currentTimeMillis()),
                    lastUsedDate = System.currentTimeMillis(),
                    launchCount = o.optInt("launchCount", 0),
                    isEnabled = o.optBoolean("enabled", true),
                    profileId = profileId,
                    appType = o.optString("type", WebAppEntity.TYPE_PWA),
                )
            )
            installed++
        }

        val sites = root.optJSONArray("imported") ?: JSONArray()
        val suggestions = (0 until sites.length()).map { sites.getJSONObject(it) }.map {
            PwaSuggestionManager.PwaSuggestion(
                url = it.getString("url"),
                name = it.optString("name", it.getString("url")),
                description = "",
                iconUrl = it.optString("icon").takeIf { icon -> icon.isNotEmpty() },
            )
        }
        val imported = context.components.pwaSuggestionManager.restoreImported(suggestions)
        return Result(installed, skipped, imported)
    }
}
