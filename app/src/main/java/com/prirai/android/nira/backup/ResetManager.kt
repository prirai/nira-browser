package com.prirai.android.nira.backup

import android.content.Context
import androidx.core.content.edit
import com.prirai.android.nira.browser.bookmark.repository.BookmarkManager
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.components.UserJsManager
import com.prirai.android.nira.ext.components
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import mozilla.components.concept.engine.Engine

/** The things the Reset screen can wipe, independently of one another. */
enum class ResetItem {
    HISTORY,
    BOOKMARKS,
    SETTINGS,
    COOKIES,
    CACHE,
    PERMISSIONS,
    WEB_APPS,
    PROFILES,
}

object ResetManager {

    /** Wipes each of [items]. Returns true when the UI should be recreated to pick up reset settings. */
    suspend fun reset(context: Context, items: Set<ResetItem>): Boolean {
        val components = context.components

        if (ResetItem.HISTORY in items) {
            withContext(Dispatchers.IO) { components.historyStorage.deleteEverything() }
        }
        if (ResetItem.BOOKMARKS in items) {
            withContext(Dispatchers.IO) { BookmarkManager.getInstance(context).clear() }
        }
        if (ResetItem.COOKIES in items) {
            components.engine.clearData(
                Engine.BrowsingData.select(
                    Engine.BrowsingData.COOKIES,
                    Engine.BrowsingData.AUTH_SESSIONS,
                    Engine.BrowsingData.DOM_STORAGES,
                )
            )
        }
        if (ResetItem.CACHE in items) {
            components.engine.clearData(Engine.BrowsingData.select(Engine.BrowsingData.ALL_CACHES))
        }
        if (ResetItem.PERMISSIONS in items) {
            components.engine.clearData(Engine.BrowsingData.select(Engine.BrowsingData.PERMISSIONS))
            components.permissionStorage.removeAll()
        }
        if (ResetItem.WEB_APPS in items) {
            val manager = components.webAppManager
            manager.getAllWebApps().first().forEach { manager.uninstallWebApp(it.id) }
            components.pwaSuggestionManager.clearImported()
        }
        if (ResetItem.PROFILES in items) resetProfiles(context)
        if (ResetItem.SETTINGS in items) {
            context.getSharedPreferences(SettingsBackup.PREFERENCES, 0).edit { clear() }
            UserJsManager.removeAllOverlays(context)
        }
        return ResetItem.SETTINGS in items
    }

    /** Deletes every custom profile with its tabs and restores the Default profile's look. */
    private fun resetProfiles(context: Context) {
        val components = context.components
        val manager = ProfileManager.getInstance(context)
        val custom = manager.getAllProfiles().filter { !it.isDefault }

        val doomed = components.store.state.tabs
            .filter { tab -> custom.any { BrowserProfile.tabMatches(tab, it.id, isPrivate = false) } }
            .map { it.id }
        if (doomed.isNotEmpty()) components.tabsUseCases.removeTabs(doomed)

        manager.setActiveProfile(manager.getDefaultProfile())
        custom.forEach {
            manager.deleteProfile(it.id)
            UserJsManager.removeOverlay(context, it.id)
        }
        manager.resetDefaultProfileStyle()
    }
}
