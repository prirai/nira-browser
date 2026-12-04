package com.prirai.android.nira.browser.profile

import android.content.Context
import com.prirai.android.nira.ext.components
import mozilla.components.browser.state.selector.selectedTab

/**
 * Switching profile (or private mode) must land on a real tab of that partition: the most recently
 * used one, or a fresh new tab page created in it. Flipping the active-profile flag alone leaves
 * the previous profile's tab selected.
 */
object ProfileSwitcher {
    fun selectOrCreateTab(context: Context, profile: BrowserProfile, isPrivate: Boolean) {
        val components = context.components
        val state = components.store.state
        val selected = state.selectedTab
        if (selected != null && BrowserProfile.tabMatches(selected, profile.id, isPrivate)) return

        val target = state.tabs
            .filter { BrowserProfile.tabMatches(it, profile.id, isPrivate) }
            .maxByOrNull { it.lastAccess }

        if (target != null) {
            components.tabsUseCases.selectTab(target.id)
        } else {
            components.tabsUseCases.addTab(
                url = "about:homepage",
                selectTab = true,
                private = isPrivate,
                contextId = BrowserProfile.contextIdFor(profile, isPrivate),
            )
        }
    }
}
