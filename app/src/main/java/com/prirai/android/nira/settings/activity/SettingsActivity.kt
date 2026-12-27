package com.prirai.android.nira.settings.activity

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import com.prirai.android.nira.preferences.UserPreferences
import com.prirai.android.nira.theme.ThemeManager
import com.prirai.android.nira.ui.components.NiraSheetHeader
import com.prirai.android.nira.ui.theme.NiraTheme
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.enableEdgeToEdgeMode
import com.prirai.android.nira.ext.applyPersistentInsets
import com.prirai.android.nira.settings.fragment.SettingsFragment
import com.prirai.android.nira.theme.applyCompleteTheme

class SettingsActivity : AppCompatActivity(), PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {
    private var headerTitle by mutableStateOf("")
    private var backDepth by mutableIntStateOf(0)

    override fun onTitleChanged(title: CharSequence?, color: Int) {
        super.onTitleChanged(title, color)
        headerTitle = title?.toString().orEmpty()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        applyCompleteTheme(this)
        
        // Enable edge-to-edge with standardized approach
        enableEdgeToEdgeMode()
        
        supportActionBar?.hide()
        findViewById<ComposeView>(R.id.header).setContent {
            val prefs = UserPreferences(this)
            NiraTheme(
                darkTheme = ThemeManager.isDarkMode(this),
                amoledMode = prefs.amoledMode,
                dynamicColor = prefs.dynamicColors,
            ) {
                NiraSheetHeader(
                    title = headerTitle,
                    onClose = { finish() },
                    onBack = if (backDepth > 0) ({ onSupportNavigateUp() }) else null,
                    showClose = backDepth == 0,
                    showDragHandle = false,
                    dividerAlpha = null,
                )
            }
        }

        // Apply background color for AMOLED mode
        val bgColor = com.prirai.android.nira.theme.ThemeManager.getBackgroundColor(this)
        window.decorView.setBackgroundColor(bgColor)
        findViewById<android.view.View>(R.id.container)?.setBackgroundColor(bgColor)

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.container, SettingsFragment())
                .commit()
            // Deep link straight into a settings page; back returns to the main list.
            intent.getStringExtra(EXTRA_OPEN_FRAGMENT)?.let { className ->
                supportFragmentManager.beginTransaction()
                    .replace(R.id.container, supportFragmentManager.fragmentFactory.instantiate(classLoader, className))
                    .addToBackStack(null)
                    .commit()
                intent.getStringExtra(EXTRA_OPEN_TITLE)?.let { title = it }
            }
        }

        findViewById<View>(R.id.header)?.applyPersistentInsets(applyBottom = false)
        findViewById<View>(R.id.container)?.applyPersistentInsets(applyTop = false)

        title = getString(R.string.settings)
        supportFragmentManager.addOnBackStackChangedListener {
            backDepth = supportFragmentManager.backStackEntryCount
            if (supportFragmentManager.backStackEntryCount == 0) {
                title = getString(R.string.settings)
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        if (supportFragmentManager.backStackEntryCount > 0) {
            supportFragmentManager.popBackStack()
            return true
        }
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    override fun onPreferenceStartFragment(
        caller: PreferenceFragmentCompat,
        pref: Preference
    ): Boolean {
        // Instantiate the new Fragment
        val args = pref.extras
        val fragment = supportFragmentManager.fragmentFactory.instantiate(
            classLoader,
            pref.fragment ?: return false
        ).apply {
            arguments = args
            setTargetFragment(caller, 0)
        }

        // Replace the existing Fragment with the new Fragment
        supportFragmentManager.beginTransaction()
            .replace(R.id.container, fragment)
            .addToBackStack(null)
            .commit()
        
        // Update the title to the preference title
        title = pref.title
        
        return true
    }

    companion object {
        const val EXTRA_OPEN_FRAGMENT = "open_fragment"
        const val EXTRA_OPEN_TITLE = "open_title"
    }
}
