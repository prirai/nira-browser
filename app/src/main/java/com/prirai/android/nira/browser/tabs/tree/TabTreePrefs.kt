package com.prirai.android.nira.browser.tabs.tree

import android.content.Context

/** Tab Settings (Sidebery-style). Keys match res/xml/preferences_tab_settings.xml. */
object TabTreePrefs {
    private fun sp(c: Context) = c.getSharedPreferences("scw_preferences", Context.MODE_PRIVATE)

    fun showGuides(c: Context) = sp(c).getBoolean("tree_show_guides", true)
    fun indentDp(c: Context) = (sp(c).getString("tree_indent", "18") ?: "18").toIntOrNull() ?: 18
    fun accordion(c: Context) = sp(c).getBoolean("tree_accordion", false)
    fun autoReveal(c: Context) = sp(c).getBoolean("tree_auto_reveal", true)
    fun hiddenCount(c: Context) = sp(c).getBoolean("tree_hidden_count", true)
    fun barOutline(c: Context) = sp(c).getBoolean("tree_bar_outline", true)

    /** "keep" closes only the tab, "folded" also closes children of a folded branch, "all" always closes the branch. */
    fun closePolicy(c: Context) = sp(c).getString("tree_close_children", "folded") ?: "folded"
}
