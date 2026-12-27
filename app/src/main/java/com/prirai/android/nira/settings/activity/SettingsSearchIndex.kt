package com.prirai.android.nira.settings.activity

import android.content.Context
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import com.prirai.android.nira.R

data class SettingsSearchEntry(
    val title: String,
    val summary: String,
    val key: String?,
    val pageTitle: String,
    val fragment: String,
)

/** Flattens every settings page's XML into searchable entries. */
object SettingsSearchIndex {
    private const val PKG = "com.prirai.android.nira.settings.fragment."

    private val pages = listOf(
        PKG + "GeneralSettingsFragment" to R.xml.preferences_general,
        PKG + "SyncSettingsFragment" to R.xml.preferences_sync,
        PKG + "PrivacyAndSecuritySettingsFragment" to R.xml.preferences_privacy_and_security,
        PKG + "CustomizationSettingsFragment" to R.xml.preferences_customization,
        PKG + "TabSettingsFragment" to R.xml.preferences_tab_settings,
        PKG + "ImportExportSettingsFragment" to R.xml.preferences_import_export,
        PKG + "AdvancedSettingsFragment" to R.xml.preferences_advanced,
        PKG + "AboutSettingsFragment" to R.xml.preferences_about,
    )

    fun build(context: Context): List<SettingsSearchEntry> {
        val manager = PreferenceManager(context)
        val pageTitles = runCatching {
            collect(manager.inflateFromResource(context, R.xml.preferences_headers, null))
                .mapNotNull { p -> p.fragment?.let { it to p.title.toString() } }.toMap()
        }.getOrDefault(emptyMap())

        return pages.flatMap { (fragment, xml) ->
            runCatching {
                val pageTitle = pageTitles[fragment].orEmpty()
                collect(manager.inflateFromResource(context, xml, null))
                    .filter { it !is PreferenceGroup && !it.title.isNullOrBlank() }
                    .map {
                        SettingsSearchEntry(
                            title = it.title.toString(),
                            summary = it.summary?.toString().orEmpty(),
                            key = it.key,
                            pageTitle = pageTitle,
                            fragment = fragment,
                        )
                    }
            }.getOrDefault(emptyList())
        }
    }

    private fun collect(group: PreferenceGroup): List<Preference> =
        (0 until group.preferenceCount).flatMap { i ->
            val p = group.getPreference(i)
            if (p is PreferenceGroup) listOf(p) + collect(p) else listOf(p)
        }
}
