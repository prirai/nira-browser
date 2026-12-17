package com.prirai.android.nira.components

import android.content.Context
import android.net.Uri
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.preferences.UserPreferences
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File

/**
 * Supplies Gecko's preferences through a standard Mozilla `user.js`.
 *
 * Gecko reads `user.js` from the profile directory on every startup, right after `prefs.js`,
 * and applies it as user-set prefs, so it overrides anything saved from about:config.
 *
 * The file written is `base + overlay`:
 *  - base: the bundled `assets/user.js` (suggested prefs), unless the user turned
 *    "Keep suggested prefs as base" off;
 *  - overlay: prefs the user imported for the active Nira profile (see [saveOverlay]); they win
 *    over the base.
 *
 * Gecko has one pref store per process, so only the overlay of the profile that is active at
 * launch is applied; [restartNeeded] reports when switching profiles changed the effective prefs.
 */
object UserJsManager {

    private const val BUNDLED_ASSET = "user.js"
    private const val OVERLAY_DIR = "userjs"
    private const val APPLIED_KEYS_FILE = "userjs_applied_keys.txt"
    private const val PROFILE_ROOT = "mozilla"
    private const val NEW_PROFILE_DIR = "nira.default"
    private const val MAX_IMPORT_BYTES = 2 * 1024 * 1024

    @Volatile
    private var appliedFingerprint: Int? = null

    /** A key whose value needs a decision: it differs from the suggested value and/or is repeated in the file. */
    class Conflict(
        val key: String,
        /** The suggested (base) value, or null when the key is not in the base. */
        val suggested: String?,
        /** Distinct values from the imported file, last one first. */
        val values: List<String>,
    )

    class Analysis(
        val additions: List<Pair<String, String>>,
        val conflicts: List<Conflict>,
        val unchanged: Int,
        /** Whether the suggested base is in use, i.e. whether conflicts can arise against it. */
        val baseEnabled: Boolean,
    )

    // ── Import ──────────────────────────────────────────────────────────────

    fun readImport(context: Context, uri: Uri): String {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytes(MAX_IMPORT_BYTES + 1) }
            ?: error("Cannot open file")
        require(bytes.size <= MAX_IMPORT_BYTES) { "File is larger than 2 MB" }
        return bytes.toString(Charsets.UTF_8)
    }

    fun analyse(context: Context, text: String): Analysis {
        val parsed = UserJsParser.parse(text)
        require(parsed.prefs.isNotEmpty()) { "No user_pref(...) entries found" }
        val baseEnabled = UserPreferences(context).keepSuggestedPrefs
        val base = if (baseEnabled) bundledPrefs(context) else emptyMap()

        val additions = mutableListOf<Pair<String, String>>()
        val conflicts = mutableListOf<Conflict>()
        var unchanged = 0
        for ((key, last) in parsed.prefs) {
            val values = parsed.repeated[key]?.reversed() ?: listOf(last)
            val suggested = base[key]
            when {
                suggested == null && values.size == 1 -> additions += key to last
                suggested == last && values.size == 1 -> unchanged++
                else -> conflicts += Conflict(key, suggested, if (last in values) listOf(last) + (values - last) else values)
            }
        }
        return Analysis(additions, conflicts, unchanged, baseEnabled)
    }

    /** The prefs to store for a profile: every addition plus each conflict resolved to something other than the base. */
    fun buildOverlay(analysis: Analysis, choices: Map<String, String>): Map<String, String> {
        val overlay = LinkedHashMap<String, String>()
        analysis.additions.forEach { (k, v) -> overlay[k] = v }
        for (c in analysis.conflicts) {
            val chosen = choices[c.key] ?: c.values.first()
            if (chosen != c.suggested) overlay[c.key] = chosen
        }
        return overlay
    }

    // ── Per-profile overlay storage ─────────────────────────────────────────

    private fun overlayFile(context: Context, profileId: String): File {
        val safe = profileId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(File(context.filesDir, OVERLAY_DIR), "$safe.js")
    }

    fun overlayFor(context: Context, profileId: String): Map<String, String> {
        val file = overlayFile(context, profileId)
        return if (file.isFile) UserJsParser.parse(file.readText()).prefs else emptyMap()
    }

    /** Stores [overlay] for each of [profileIds], replacing whatever those profiles had. */
    fun saveOverlay(context: Context, profileIds: Collection<String>, overlay: Map<String, String>) {
        val text = UserJsParser.render(overlay)
        for (id in profileIds) {
            val file = overlayFile(context, id)
            file.parentFile?.mkdirs()
            if (overlay.isEmpty()) file.delete() else file.writeText(text)
        }
    }

    fun removeOverlay(context: Context, profileId: String) {
        overlayFile(context, profileId).delete()
    }

    /** Every stored overlay as profile id to rendered `user.js` text. */
    fun allOverlays(context: Context): Map<String, String> =
        File(context.filesDir, OVERLAY_DIR).listFiles { f -> f.extension == "js" }
            ?.associate { it.nameWithoutExtension to it.readText() }.orEmpty()

    fun removeAllOverlays(context: Context) {
        File(context.filesDir, OVERLAY_DIR).deleteRecursively()
    }

    // ── Applying ────────────────────────────────────────────────────────────

    private fun bundledPrefs(context: Context): Map<String, String> =
        context.assets.open(BUNDLED_ASSET).use { UserJsParser.parse(it.readBytes().toString(Charsets.UTF_8)).prefs }

    private fun effectivePrefs(context: Context, profileId: String): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        if (UserPreferences(context).keepSuggestedPrefs) merged.putAll(bundledPrefs(context))
        merged.putAll(overlayFor(context, profileId))
        return merged
    }

    private fun activeProfileId(context: Context): String =
        runCatching { ProfileManager.getInstance(context).getActiveProfile().id }.getOrDefault("default")

    /** True when the active profile's effective prefs differ from the ones Gecko was started with. */
    fun restartNeeded(context: Context): Boolean {
        val applied = appliedFingerprint ?: return false
        return effectivePrefs(context, activeProfileId(context)).hashCode() != applied
    }

    /**
     * Installs the effective `user.js` into the Gecko profile and points the runtime at that
     * profile. Must be called before [GeckoRuntimeSettings.Builder.build].
     *
     * Gecko persists every pref it loaded from `user.js` into `prefs.js` on shutdown, so
     * simply deleting a pref from `user.js` would not revert it; prefs we applied earlier and
     * no longer apply are therefore removed from `prefs.js` here, restoring Gecko's defaults.
     */
    fun applyTo(context: Context, builder: GeckoRuntimeSettings.Builder) {
        val profileDir = resolveProfileDir(context)
        profileDir.mkdirs()
        val prefs = effectivePrefs(context, activeProfileId(context))

        val keysFile = File(context.filesDir, APPLIED_KEYS_FILE)
        val previous = runCatching { keysFile.readLines().filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())
        val dropped = previous - prefs.keys
        if (dropped.isNotEmpty()) removeFromPrefsJs(File(profileDir, "prefs.js"), dropped)
        if (previous != prefs.keys) keysFile.writeText(prefs.keys.joinToString("\n"))

        val target = File(profileDir, "user.js")
        if (prefs.isEmpty()) {
            target.delete()
        } else {
            val desired = UserJsParser.render(prefs)
            val current = runCatching { if (target.isFile) target.readText() else null }.getOrNull()
            if (current != desired) target.writeText(desired)
        }
        appliedFingerprint = prefs.hashCode()
        builder.arguments(arrayOf("-profile", profileDir.absolutePath))
    }

    private fun removeFromPrefsJs(prefsJs: File, keys: Set<String>) {
        if (!prefsJs.isFile) return
        val kept = prefsJs.readLines().filterNot { line ->
            val t = line.trimStart()
            t.startsWith("user_pref(") && UserJsParser.parse(t).prefs.keys.any { it in keys }
        }
        prefsJs.writeText(kept.joinToString("\n", postfix = "\n"))
    }

    /**
     * Reuses the profile Gecko already created (`files/mozilla/<salt>.default`) so existing
     * cookies, logins and extensions are kept; fresh installs get [NEW_PROFILE_DIR].
     */
    private fun resolveProfileDir(context: Context): File {
        val root = File(context.filesDir, PROFILE_ROOT)
        val existing = root.listFiles { f -> f.isDirectory && f.name.contains(".default") }
            ?.filter { File(it, "prefs.js").isFile }
            ?.maxByOrNull { File(it, "prefs.js").lastModified() }
        return existing ?: File(root, NEW_PROFILE_DIR)
    }

    /**
     * Typed setters have no pref equivalent in user.js; the in-app fingerprinting-protection
     * switch drives them directly. Must be called after [GeckoRuntimeSettings.Builder.build].
     */
    fun applyTypedSettings(context: Context, settings: GeckoRuntimeSettings) {
        val enabled = UserPreferences(context).resistFingerprinting
        settings.setFingerprintingProtection(enabled)
        settings.setFingerprintingProtectionPrivateBrowsing(enabled)
    }
}
