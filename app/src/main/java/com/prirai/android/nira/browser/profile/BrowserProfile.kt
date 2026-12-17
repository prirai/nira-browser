package com.prirai.android.nira.browser.profile

import java.util.UUID

/**
 * Represents a browser profile with isolated browsing data
 * Each profile has its own cookies, session storage, and tabs
 */
data class BrowserProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val color: Int,
    /** Optional second accent; 0 means none. */
    val secondaryColor: Int = 0,
    val emoji: String = "👤",
    val isDefault: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        /**
         * The default profile that exists for all users
         * Replaces the old "Normal" mode
         */
        fun getDefaultProfile() = BrowserProfile(
            id = "default",
            name = "Default",
            color = com.prirai.android.nira.theme.ColorConstants.Profiles.DEFAULT_COLOR,
            secondaryColor = com.prirai.android.nira.theme.ColorConstants.Profiles.DEFAULT_SECONDARY_COLOR,
            emoji = "👤",
            isDefault = true
        )
        
        /**
         * Predefined colors for new profiles
         */
        val PROFILE_COLORS = com.prirai.android.nira.theme.ColorConstants.Profiles.COLORS
        
        /**
         * Predefined profile avatars: stable icon KEYS (see [ProfileIcons]),
         * stored in the same String field the old emoji list used - no
         * schema change. Legacy emoji values map to icons at render time.
         */
        val PROFILE_EMOJIS = ProfileIcons.KEYS

        /**
         * Get the icon key for a profile picker index
         */
        fun getEmojiForIndex(index: Int): String {
            return PROFILE_EMOJIS.getOrElse(index) { ProfileIcons.KEYS.first() }
        }

        /**
         * Canonical mapping from a (profile, private-mode) tuple to the
         * `contextId` string we persist on `TabSessionState` and
         * `TabGroup` rows.
         *
         * The built-in default profile is deliberately mapped to `null`
         * so it shares Gecko's default storage partition with custom
         * tabs (external VIEW intents) - keeping cookies and site data
         * aligned across the two surfaces. See
         * [com.prirai.android.nira.browser.profile.DefaultProfileTabMigration]
         * for the migration that cleared the previous
         * `"profile_default"` sentinel.
         */
        fun contextIdFor(profileId: String, isPrivate: Boolean = false): String? = when {
            isPrivate -> "private"
            profileId == "default" -> null
            else -> "profile_$profileId"
        }

        /**
         * Profile id that owns a tab's [contextId]. `null`, the legacy `"profile_default"`
         * sentinel and a stray `"private"` all resolve to the default profile.
         */
        fun profileIdOf(contextId: String?): String = when (contextId) {
            null, "profile_default", "private" -> "default"
            else -> contextId.removePrefix("profile_")
        }

        /**
         * The single rule deciding whether [tab] is listed for the given mode/profile.
         * Every tab bar, counter and sheet must use this instead of comparing contextIds.
         */
        fun tabMatches(
            tab: mozilla.components.browser.state.state.TabSessionState,
            profileId: String,
            isPrivate: Boolean
        ): Boolean = tab.content.private == isPrivate && (isPrivate || profileIdOf(tab.contextId) == profileId)

        /** @see contextIdFor */
        fun contextIdFor(profile: BrowserProfile, isPrivate: Boolean = false): String? =
            contextIdFor(profile.id, isPrivate)
    }
}
