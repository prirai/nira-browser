package com.prirai.android.nira.browser.profile

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.prirai.android.nira.browser.tabgroups.UnifiedTabGroupManager
import com.prirai.android.nira.ext.components
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mozilla.components.browser.state.action.ContentAction
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Export and import of browser profiles as ZIP files.
 *
 * ZIP contents (for one profile; a complete backup nests several under `profiles/<id>/`):
 *   manifest.json  — version/timestamp metadata
 *   profile.json   — name, colours and icon
 *   tabs.json      — the profile's open tabs (url, title) and the tab groups they belong to
 *
 * Cookies, history and passwords live inside the engine and are not included. Restored tabs
 * are created unloaded, so they appear in the tab list and load when opened.
 */
class ProfileExportManager private constructor(private val context: Context) {

    companion object {
        private const val EXPORT_VERSION = 2
        private const val APP_VERSION = "nira-1.0"
        private const val PROVIDER_AUTHORITY_SUFFIX = ".fileprovider"

        @Volatile
        private var instance: ProfileExportManager? = null

        fun getInstance(context: Context): ProfileExportManager =
            instance ?: synchronized(this) {
                instance ?: ProfileExportManager(context.applicationContext).also { instance = it }
            }
    }

    class TabsRestored(val profile: BrowserProfile, val tabs: Int)

    // ── Export ──────────────────────────────────────────────────────────────

    /** Exports [profile] to a ZIP in the cache dir and returns a shareable `content://` URI. */
    suspend fun exportProfile(profile: BrowserProfile): Uri = withContext(Dispatchers.IO) {
        val timestamp = System.currentTimeMillis()
        val safeName = profile.name.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        val exportFile = File(context.cacheDir, "nira_profile_${safeName}_$timestamp.zip")
        exportFile.outputStream().buffered().use { writeProfileZip(profile, it) }
        FileProvider.getUriForFile(context, context.packageName + PROVIDER_AUTHORITY_SUFFIX, exportFile)
    }

    /** Exports [profile] to a ZIP at [uri], e.g. a document the user picked. */
    suspend fun exportProfileTo(profile: BrowserProfile, uri: Uri) = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(uri) ?: throw IllegalArgumentException("Cannot open file")
        out.buffered().use { writeProfileZip(profile, it) }
    }

    private fun writeProfileZip(profile: BrowserProfile, out: OutputStream) {
        ZipOutputStream(out).use { zos ->
            writeEntry(zos, "manifest.json", buildManifestJson(System.currentTimeMillis()))
            writeProfileEntries(zos, "", profile)
        }
    }

    /** Writes `profile.json` and `tabs.json` for [profile] under [prefix]. */
    fun writeProfileEntries(zos: ZipOutputStream, prefix: String, profile: BrowserProfile) {
        writeEntry(zos, "${prefix}profile.json", buildProfileJson(profile))
        writeEntry(zos, "${prefix}tabs.json", buildTabsJson(profile))
    }

    fun buildManifestJson(timestamp: Long, format: String = "nira-profile"): String =
        JSONObject().apply {
            put("format", format)
            put("version", EXPORT_VERSION)
            put("exportedAt", timestamp)
            put("appVersion", APP_VERSION)
        }.toString()

    private fun buildProfileJson(profile: BrowserProfile): String =
        JSONObject().apply {
            put("id", profile.id)
            put("name", profile.name)
            put("color", profile.color)
            put("secondaryColor", profile.secondaryColor)
            put("emoji", profile.emoji)
            put("isDefault", profile.isDefault)
            put("createdAt", profile.createdAt)
        }.toString()

    private fun buildTabsJson(profile: BrowserProfile): String {
        val groupManager = UnifiedTabGroupManager.getInstance(context)
        val tabs = context.components.store.state.tabs
            .filter { BrowserProfile.tabMatches(it, profile.id, isPrivate = false) && !it.content.url.startsWith("about:") }

        val groupsById = LinkedHashMap<String, JSONObject>()
        val tabArray = JSONArray()
        for (tab in tabs) {
            val group = groupManager.getGroupForTab(tab.id)
            if (group != null && group.id !in groupsById) {
                groupsById[group.id] = JSONObject().apply {
                    put("id", group.id)
                    put("name", group.name)
                    put("color", group.color)
                }
            }
            tabArray.put(JSONObject().apply {
                put("url", tab.content.url)
                put("title", tab.content.title)
                put("group", group?.id)
            })
        }
        return JSONObject().apply {
            put("tabs", tabArray)
            put("groups", JSONArray(groupsById.values.toList()))
        }.toString()
    }

    // ── Import ──────────────────────────────────────────────────────────────

    /**
     * Imports a profile from a ZIP and returns it with the number of tabs restored.
     *
     * @throws IllegalArgumentException if the ZIP is not a valid Nira export.
     */
    suspend fun importProfile(zipUri: Uri): TabsRestored = withContext(Dispatchers.IO) {
        val entries = readZipEntries(zipUri)
        val manifest = entries["manifest.json"]?.let { JSONObject(it) }
        if (manifest == null || manifest.optInt("version", 0) < 1 || "profile.json" !in entries) {
            throw IllegalArgumentException("Not a valid Nira profile export")
        }
        restoreProfile(entries, "", keepId = false)
    }

    /**
     * Restores the profile stored under [prefix] in [entries]. With [keepId] the profile keeps its
     * stored id (updating a local profile with that id); otherwise a fresh profile is created,
     * renamed if the name is taken.
     */
    suspend fun restoreProfile(entries: Map<String, String>, prefix: String, keepId: Boolean): TabsRestored {
        val obj = JSONObject(entries["${prefix}profile.json"] ?: throw IllegalArgumentException("Missing profile"))
        val manager = ProfileManager.getInstance(context)
        val color = obj.optInt("color", BrowserProfile.PROFILE_COLORS.first())
        val secondary = obj.optInt("secondaryColor", 0)
        val emoji = obj.optString("emoji", "👤")

        val profile = when {
            obj.optBoolean("isDefault") -> manager.restoreProfile(
                manager.getDefaultProfile().copy(color = color, secondaryColor = secondary, emoji = emoji)
            )
            keepId -> manager.restoreProfile(
                BrowserProfile(
                    id = obj.getString("id"),
                    name = obj.optString("name", "Imported Profile"),
                    color = color,
                    secondaryColor = secondary,
                    emoji = emoji,
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                )
            )
            else -> {
                val name = obj.optString("name", "Imported Profile")
                val taken = manager.getAllProfiles().map { it.name }
                manager.createProfile(if (name in taken) "$name (imported)" else name, color, emoji, secondary)
            }
        }
        val tabs = entries["${prefix}tabs.json"]?.let { restoreTabs(profile, it) } ?: 0
        return TabsRestored(profile, tabs)
    }

    /** Opens the tabs in [tabsJson] for [profile], skipping URLs it already has, and rebuilds their groups. */
    private suspend fun restoreTabs(profile: BrowserProfile, tabsJson: String): Int {
        val root = JSONObject(tabsJson)
        val tabs = root.optJSONArray("tabs") ?: return 0
        val components = context.components
        val contextId = BrowserProfile.contextIdFor(profile.id)
        val open = components.store.state.tabs
            .filter { BrowserProfile.tabMatches(it, profile.id, isPrivate = false) }
            .map { it.content.url }
            .toMutableSet()

        val idsByGroup = LinkedHashMap<String, MutableList<String>>()
        var restored = 0
        for (i in 0 until tabs.length()) {
            val o = tabs.getJSONObject(i)
            val url = o.optString("url")
            if (url.isEmpty() || !open.add(url)) continue
            val id = components.tabsUseCases.addTab(url, selectTab = false, startLoading = false, contextId = contextId)
            o.optString("title").takeIf { it.isNotEmpty() }?.let {
                components.store.dispatch(ContentAction.UpdateTitleAction(id, it))
            }
            o.optString("group").takeIf { it.isNotEmpty() && it != "null" }
                ?.let { idsByGroup.getOrPut(it) { mutableListOf() } += id }
            restored++
        }

        val groups = root.optJSONArray("groups") ?: JSONArray()
        val groupManager = UnifiedTabGroupManager.getInstance(context)
        for (i in 0 until groups.length()) {
            val g = groups.getJSONObject(i)
            val ids = idsByGroup[g.optString("id")] ?: continue
            groupManager.createGroup(
                tabIds = ids,
                name = g.optString("name").ifEmpty { null },
                color = if (g.has("color")) g.getInt("color") else null,
                contextId = contextId,
            )
        }
        return restored
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    fun readZipEntries(zipUri: Uri): Map<String, String> {
        val inputStream = context.contentResolver.openInputStream(zipUri)
            ?: throw IllegalArgumentException("Cannot open file")
        val entries = mutableMapOf<String, String>()
        try {
            ZipInputStream(inputStream.buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    entries[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: java.util.zip.ZipException) {
            throw IllegalArgumentException("Not a ZIP file", e)
        }
        return entries
    }

    fun writeEntry(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }
}
