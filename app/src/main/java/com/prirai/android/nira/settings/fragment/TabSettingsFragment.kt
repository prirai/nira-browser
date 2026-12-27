package com.prirai.android.nira.settings.fragment

import android.os.Bundle
import com.prirai.android.nira.R

class TabSettingsFragment : BaseSettingsFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences_tab_settings, rootKey)
    }
}
