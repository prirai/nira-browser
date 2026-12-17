package com.prirai.android.nira.backup

import android.content.Context
import android.net.Uri
import com.prirai.android.nira.browser.bookmark.repository.BookmarkManager
import com.prirai.android.nira.browser.profile.ProfileExportManager
import com.prirai.android.nira.browser.profile.ProfileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.zip.ZipOutputStream

/**
 * One ZIP holding everything user-owned: every profile with its open tabs and groups,
 * bookmarks (Netscape HTML), settings with the `user.js` overlays, and web apps.
 *
 *   manifest.json, settings.json, bookmarks.html, webapps.json, profiles/<id>/{profile,tabs}.json
 *
 * Restoring merges into what is already on the device; settings are overwritten key by key.
 */
class FullBackup(private val context: Context) {

    class Summary(val profiles: Int, val tabs: Int, val bookmarks: Int, val webApps: Int, val importedSites: Int)

    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        val profiles = ProfileExportManager.getInstance(context)
        val out = context.contentResolver.openOutputStream(uri) ?: throw IllegalArgumentException("Cannot open file")
        ZipOutputStream(out.buffered()).use { zos ->
            profiles.writeEntry(zos, "manifest.json", profiles.buildManifestJson(System.currentTimeMillis(), FORMAT))
            profiles.writeEntry(zos, "settings.json", SettingsBackup.export(context))
            profiles.writeEntry(zos, "bookmarks.html", BookmarkHtml.export(BookmarkManager.getInstance(context)))
            profiles.writeEntry(zos, "webapps.json", WebAppBackup.export(context))
            for (profile in ProfileManager.getInstance(context).getAllProfiles()) {
                profiles.writeProfileEntries(zos, "profiles/${profile.id}/", profile)
            }
        }
    }

    suspend fun restore(uri: Uri): Summary = withContext(Dispatchers.IO) {
        val profiles = ProfileExportManager.getInstance(context)
        val entries = profiles.readZipEntries(uri)
        val manifest = entries["manifest.json"]?.let { JSONObject(it) }
        require(manifest?.optString("format") == FORMAT) { "Not a Nira backup" }

        // Profiles first: web apps and user.js overlays refer to them by id.
        val prefixes = entries.keys.filter { it.startsWith("profiles/") && it.endsWith("/profile.json") }
            .map { it.removeSuffix("profile.json") }
        var tabs = 0
        for (prefix in prefixes) tabs += profiles.restoreProfile(entries, prefix, keepId = true).tabs

        val bookmarks = entries["bookmarks.html"]
            ?.let { BookmarkHtml.import(BookmarkManager.getInstance(context), it) } ?: 0
        val webApps = entries["webapps.json"]?.let { WebAppBackup.import(context, it) }
        entries["settings.json"]?.let { SettingsBackup.import(context, it) }

        Summary(prefixes.size, tabs, bookmarks, webApps?.installed ?: 0, webApps?.imported ?: 0)
    }

    private companion object {
        const val FORMAT = "nira-backup"
    }
}
