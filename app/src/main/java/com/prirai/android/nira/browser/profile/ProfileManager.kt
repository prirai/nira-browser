package com.prirai.android.nira.browser.profile

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.prirai.android.nira.browser.SearchEnginePreferences
import com.prirai.android.nira.ext.components
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException

/**
 * Manages browser profiles - creation, deletion, and persistence
 * Profiles are stored in SharedPreferences as JSON (`profiles` key, a
 * JSONArray of profile objects).
 *
 * # JSON format
 * The on-disk shape is the field-for-field dump of [BrowserProfile]:
 * `[{"id":"...","name":"...","color":12345,"emoji":"...","isDefault":false,"createdAt":169...}]`.
 * This matches the Moshi output that previous versions wrote, so existing
 * installs read correctly without any migration shim.
 *
 * # Why not Moshi
 * The previous implementation used Moshi + `KotlinJsonAdapterFactory`, which
 * pulls in kotlin-reflect. kotlin-reflect is a ~2.5 MB jar that classloads
 * on first use; `ProfileManager.getActiveProfile()` is called from
 * `BrowserActivity.onCreate` on the main thread, so the first launch paid
 * 20-60 ms of reflection classload on the critical path. Six-field manual
 * JSON mapping via Android's bundled `org.json` is zero-dependency and runs
 * in microseconds.
 */
class ProfileManager(private val context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Scope used for the fire-and-forget work in setActiveProfile. Reusing a
    // single scope avoids allocating a transient CoroutineScope on every call
    // (the previous `kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch`
    // pattern created a new scope per call that was never cancelled).
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _profilesVersion = MutableStateFlow(0)

    /** Bumps whenever a profile is created, edited, deleted or becomes active so UI can re-read profile styling. */
    val profilesVersion: StateFlow<Int> = _profilesVersion.asStateFlow()

    companion object {
        private const val PREFS_NAME = "profile_manager"
        private const val KEY_PROFILES = "profiles"
        private const val KEY_DEFAULT_STYLE = "default_profile_style"
        private const val KEY_ACTIVE_PROFILE_ID = "active_profile_id"
        private const val KEY_LAST_PRIVATE_PROFILE = "last_private_profile"

        @Volatile
        private var instance: ProfileManager? = null

        fun getInstance(context: Context): ProfileManager {
            return instance ?: synchronized(this) {
                instance ?: ProfileManager(context.applicationContext).also { instance = it }
            }
        }

        // Field names - kept in sync with [BrowserProfile] property names so
        // the on-disk format is drop-in compatible with the previous Moshi
        // serialisation. Changing any of these is a format break and requires
        // a migration.
        private const val F_ID = "id"
        private const val F_NAME = "name"
        private const val F_COLOR = "color"
        private const val F_SECONDARY_COLOR = "secondaryColor"
        private const val F_EMOJI = "emoji"
        private const val F_IS_DEFAULT = "isDefault"
        private const val F_CREATED_AT = "createdAt"

        private fun BrowserProfile.toJson(): JSONObject = JSONObject().apply {
            put(F_ID, id)
            put(F_NAME, name)
            put(F_COLOR, color)
            put(F_SECONDARY_COLOR, secondaryColor)
            put(F_EMOJI, emoji)
            put(F_IS_DEFAULT, isDefault)
            put(F_CREATED_AT, createdAt)
        }

        private fun JSONObject.toProfile(): BrowserProfile = BrowserProfile(
            id = optString(F_ID, java.util.UUID.randomUUID().toString()),
            name = optString(F_NAME, ""),
            color = optInt(F_COLOR, 0),
            secondaryColor = optInt(F_SECONDARY_COLOR, 0),
            emoji = optString(F_EMOJI, "\uD83D\uDC64"), // 👤
            isDefault = optBoolean(F_IS_DEFAULT, false),
            createdAt = optLong(F_CREATED_AT, System.currentTimeMillis()),
        )
    }

    /**
     * Get all profiles (excluding private mode)
     * Always includes the default profile
     */
    fun getAllProfiles(): List<BrowserProfile> {
        val json = prefs.getString(KEY_PROFILES, null)
        val defaultProfile = getDefaultProfile()
        val cached = profilesCache
        if (cached != null && cached.json == json && cached.default == defaultProfile) return cached.profiles

        val profiles = if (json != null) {
            parseProfilesJson(json)
        } else {
            emptyList()
        }

        // Always ensure default profile exists
        val result = if (profiles.none { it.id == defaultProfile.id }) {
            listOf(defaultProfile) + profiles
        } else {
            profiles
        }
        profilesCache = ProfilesCache(json, defaultProfile, result)
        return result
    }

    private class ProfilesCache(val json: String?, val default: BrowserProfile, val profiles: List<BrowserProfile>)

    // Read on every tab-bar/theme pass, so parse only when the stored JSON actually changes.
    @Volatile
    private var profilesCache: ProfilesCache? = null

    @Volatile
    private var defaultCache: Pair<String?, BrowserProfile>? = null

    /** The built-in default profile with the user's saved colour / icon applied. */
    fun getDefaultProfile(): BrowserProfile {
        val json = prefs.getString(KEY_DEFAULT_STYLE, null)
        defaultCache?.let { if (it.first == json) return it.second }
        return parseDefaultProfile(json).also { defaultCache = json to it }
    }

    private fun parseDefaultProfile(json: String?): BrowserProfile {
        val base = BrowserProfile.getDefaultProfile()
        json ?: return base
        return try {
            val obj = JSONObject(json)
            base.copy(
                color = obj.optInt(F_COLOR, base.color),
                secondaryColor = obj.optInt(F_SECONDARY_COLOR, 0).takeIf { it != 0 } ?: base.secondaryColor,
                emoji = obj.optString(F_EMOJI, base.emoji),
            )
        } catch (e: JSONException) {
            base
        }
    }

    private fun parseProfilesJson(json: String): List<BrowserProfile> {
        return try {
            val array = JSONArray(json)
            val out = ArrayList<BrowserProfile>(array.length())
            for (i in 0 until array.length()) {
                out.add(array.getJSONObject(i).toProfile())
            }
            out
        } catch (e: JSONException) {
            android.util.Log.w("ProfileManager", "Malformed profiles JSON, dropping value", e)
            emptyList()
        }
    }

    private fun List<BrowserProfile>.toJsonString(): String {
        val array = JSONArray()
        forEach { array.put(it.toJson()) }
        return array.toString()
    }
    
    /**
     * Get the currently active profile
     */
    fun getActiveProfile(): BrowserProfile {
        val activeId = prefs.getString(KEY_ACTIVE_PROFILE_ID, "default")
        return getAllProfiles().find { it.id == activeId } ?: getDefaultProfile()
    }
    
    /**
     * Set the active profile
     */
    fun setActiveProfile(profile: BrowserProfile) {
        prefs.edit { putString(KEY_ACTIVE_PROFILE_ID, profile.id) }
        _profilesVersion.value++
        // Reuse the long-lived ioScope instead of allocating a one-shot
        // CoroutineScope per call. The restart check parses user.js, so it
        // must stay off the main thread or every switch stutters.
        ioScope.launch {
            ProfileAddonPolicy.applyForProfile(context, profile.id)
            SearchEnginePreferences.apply(context, private = false)
            if (com.prirai.android.nira.components.UserJsManager.restartNeeded(context)) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(
                        context, com.prirai.android.nira.R.string.gecko_prefs_profile_restart, android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
    
    /**
     * Points private mode and the active profile at the partition of [tab], so the tab
     * is guaranteed to be listed by the tab bar. Unknown profiles fall back to default.
     */
    fun syncToTab(tab: mozilla.components.browser.state.state.TabSessionState) {
        if (tab.content.private) {
            if (!isPrivateMode()) setPrivateMode(true)
            return
        }
        if (isPrivateMode()) setPrivateMode(false)
        val profileId = BrowserProfile.profileIdOf(tab.contextId)
        if (getActiveProfile().id == profileId) return
        setActiveProfile(getAllProfiles().find { it.id == profileId } ?: getDefaultProfile())
    }

    /**
     * Create a new profile
     */
    fun createProfile(name: String, color: Int, emoji: String, secondaryColor: Int = 0): BrowserProfile {
        val newProfile = BrowserProfile(
            name = name,
            color = color,
            secondaryColor = secondaryColor,
            emoji = emoji,
            isDefault = false
        )
        
        val profiles = getAllProfiles().toMutableList()
        profiles.add(newProfile)
        saveProfiles(profiles)
        
        return newProfile
    }
    
    /** Drops the Default profile's custom colour and icon, back to the fixed defaults. */
    fun resetDefaultProfileStyle() {
        prefs.edit { remove(KEY_DEFAULT_STYLE) }
        _profilesVersion.value++
    }

    /** Adds [profile] under its stored id (backup restore); an existing profile with that id is updated instead. */
    fun restoreProfile(profile: BrowserProfile): BrowserProfile {
        if (profile.isDefault) {
            updateProfile(profile)
            return getDefaultProfile()
        }
        if (getAllProfiles().any { it.id == profile.id }) {
            updateProfile(profile)
        } else {
            saveProfiles(getAllProfiles() + profile)
            _profilesVersion.value++
        }
        return profile
    }

    /**
     * Update an existing profile
     */
    fun updateProfile(profile: BrowserProfile) {
        if (profile.isDefault) {
            // The default profile keeps its name; only its colours and icon persist.
            val style = JSONObject().apply {
                put(F_COLOR, profile.color)
                put(F_SECONDARY_COLOR, profile.secondaryColor)
                put(F_EMOJI, profile.emoji)
            }
            prefs.edit { putString(KEY_DEFAULT_STYLE, style.toString()) }
            _profilesVersion.value++
            return
        }
        
        val profiles = getAllProfiles().toMutableList()
        val index = profiles.indexOfFirst { it.id == profile.id }
        if (index != -1) {
            profiles[index] = profile
            saveProfiles(profiles)
            _profilesVersion.value++
        }
    }
    
    /**
     * Delete a profile (cannot delete default)
     */
    fun deleteProfile(profileId: String) {
        if (profileId == "default") {
            throw IllegalArgumentException("Cannot delete default profile")
        }
        
        val profiles = getAllProfiles().toMutableList()
        profiles.removeAll { it.id == profileId }
        saveProfiles(profiles)
        
        // If deleted profile was active, switch to default
        if (getActiveProfile().id == profileId) {
            setActiveProfile(getDefaultProfile())
        }
        
        // Clean up profile-specific storage
        cleanupProfileStorage(profileId)
    }
    
    /**
     * Check if we're in private browsing mode
     */
    fun isPrivateMode(): Boolean {
        return prefs.getBoolean(KEY_LAST_PRIVATE_PROFILE, false)
    }
    
    /**
     * Set private browsing mode
     */
    fun setPrivateMode(isPrivate: Boolean) {
        val changed = isPrivateMode() != isPrivate
        prefs.edit { putBoolean(KEY_LAST_PRIVATE_PROFILE, isPrivate) }
        if (changed) _profilesVersion.value++
    }
    
    private fun saveProfiles(profiles: List<BrowserProfile>) {
        // Don't save default profile to prefs, it's generated
        val toSave = profiles.filter { !it.isDefault }
        val json = toSave.toJsonString()
        prefs.edit { putString(KEY_PROFILES, json) }
    }
    
    private fun cleanupProfileStorage(profileId: String) {
        // Delete profile-specific session storage
        val profileDir = context.getDir("profile_$profileId", Context.MODE_PRIVATE)
        profileDir.deleteRecursively()
    }

    /**
     * Migrate a tab to another profile by updating its `contextId` while
     * preserving as much tab state as possible.
     *
     * @param tabId the ID of the tab to migrate
     * @param targetProfileId the ID of the target profile (`"private"` for private mode)
     * @return true if migration was applied, false if the tab was missing or already
     *         under the target profile.
     *
     * # Implementation notes
     * mozilla-components has no upstream action that updates
     * `TabSessionState.contextId` in place, so we still remove and re-add the tab.
     * The refactor from the previous version:
     *  - Reuses the **same tab id** on re-add, so `TabGroupMember` rows and any
     *    other Nira id-keyed metadata stay valid without an extra Room update.
     *  - Copies the full `TabSessionState` (title, url, `parentId`, `readerState`,
     *    `lastAccess`, `historyMetadata`, `source`, `createdAt`, thumbnails,
     *    `hasFormData`, `desktopMode`, `contextId'`) instead of re-issuing a fresh
     *    `addTab(url, title, ...)` that discards every non-URL field.
     *  - Unlinks the live `EngineSession` before the `RemoveTabAction` so
     *    `TabsRemovedMiddleware` skips `engineSession.close()` (it only closes
     *    sessions still linked at the time of removal). We re-link the same
     *    `EngineSession` to the new tab entry immediately after adding it, so
     *    Gecko never tears down the page - form data, scroll position and
     *    JS state all survive the migration.
     *
     * If the tab has no `EngineSession` yet (e.g. lazy-restored tab that hasn't
     * been selected), the unlink/link steps are trivially no-ops and the flow
     * degrades cleanly to a pure state-copy.
     */
    fun migrateTabToProfile(tabId: String, targetProfileId: String): Boolean {
        val store = context.components.store
        val tab = store.state.tabs.find { it.id == tabId } ?: return false

        val targetContextId = BrowserProfile.contextIdFor(
            profileId = targetProfileId,
            isPrivate = targetProfileId == "private",
        )
        if (tab.contextId == targetContextId) return false

        val isTargetPrivate = targetProfileId == "private"
        val wasSelected = store.state.selectedTabId == tabId
        val existingEngineSession = tab.engineState.engineSession

        // Build a copy that keeps everything - id, engineState (minus the live
        // EngineSession which we re-link manually), content, thumbnails, index,
        // reader state, history metadata - but with the new contextId and
        // matching private flag.
        val rewritten = tab.copy(
            contextId = targetContextId,
            content = tab.content.copy(private = isTargetPrivate),
            // Detach the live session reference from the state copy so
            // AddTabAction doesn't try to reconcile it via EngineDelegateMiddleware.
            // We attach it via LinkEngineSessionAction below.
            engineState = tab.engineState.copy(engineSession = null),
        )

        // Step 1: unlink so TabsRemovedMiddleware doesn't close the session.
        if (existingEngineSession != null) {
            store.dispatch(
                mozilla.components.browser.state.action.EngineAction.UnlinkEngineSessionAction(tabId),
            )
        }

        // Step 2: remove the old entry. `selectParentIfExists = false` matches
        // the previous behavior - the caller decides selection via wasSelected.
        store.dispatch(
            mozilla.components.browser.state.action.TabListAction.RemoveTabAction(
                tabId = tabId,
                selectParentIfExists = false,
            ),
        )

        // Step 3: re-add the rewritten copy with the SAME id. `ProfileMiddleware`
        // sees a non-null contextId on the tab and passes it through unchanged
        // (see ProfileMiddleware.kt L39-L42).
        store.dispatch(
            mozilla.components.browser.state.action.TabListAction.AddTabAction(
                tab = rewritten,
                select = wasSelected,
            ),
        )

        // Step 4: re-link the surviving EngineSession, if any. This restores
        // Gecko's live page - no reload, no lost form data.
        if (existingEngineSession != null) {
            store.dispatch(
                mozilla.components.browser.state.action.EngineAction.LinkEngineSessionAction(
                    tabId = tabId,
                    engineSession = existingEngineSession,
                ),
            )
        }

        return true
    }
    
    /**
     * Migrate multiple tabs to another profile
     * @param tabIds List of tab IDs to migrate
     * @param targetProfileId The ID of the target profile ("private" for private mode)
     * @return Number of tabs successfully migrated
     */
    fun migrateTabsToProfile(tabIds: List<String>, targetProfileId: String): Int {
        var successCount = 0
        tabIds.forEach { tabId ->
            if (migrateTabToProfile(tabId, targetProfileId)) {
                successCount++
            }
        }
        return successCount
    }
}
