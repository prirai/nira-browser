package com.prirai.android.nira.settings.activity

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraSearchField
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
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
    private val searchState = TextFieldState()
    private val searchIndex by lazy { SettingsSearchIndex.build(this) }

    private fun openSearchResult(entry: SettingsSearchEntry) {
        searchState.clearText()
        val fragment = supportFragmentManager.fragmentFactory.instantiate(classLoader, entry.fragment).apply {
            arguments = Bundle().apply { entry.key?.let { putString(EXTRA_SCROLL_TO, it) } }
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.container, fragment)
            .addToBackStack(null)
            .commit()
        title = entry.pageTitle
    }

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
                Column {
                    NiraSheetHeader(
                        title = headerTitle,
                        onClose = { finish() },
                        showClose = false,
                        titleStyle = MaterialTheme.typography.headlineMedium,
                        showDragHandle = false,
                        dividerAlpha = null,
                    )
                    if (backDepth == 0) {
                        NiraSearchField(
                            state = searchState,
                            placeholder = stringResource(R.string.settings_search_hint),
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 0.dp),
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        )
                    }
                }
            }
        }

        findViewById<ComposeView>(R.id.search_results).setContent {
            val prefs = UserPreferences(this)
            NiraTheme(
                darkTheme = ThemeManager.isDarkMode(this),
                amoledMode = prefs.amoledMode,
                dynamicColor = prefs.dynamicColors,
            ) {
                val query = searchState.text.toString().trim()
                if (query.isNotEmpty() && backDepth == 0) {
                    val matches = remember(query) {
                        searchIndex.filter {
                            it.title.contains(query, true) || it.summary.contains(query, true) ||
                                it.pageTitle.contains(query, true)
                        }
                    }
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        if (matches.isEmpty()) {
                            Text(
                                stringResource(R.string.settings_search_empty),
                                modifier = Modifier.padding(24.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        LazyColumn(Modifier.fillMaxSize().navigationBarsPadding()) {
                            itemsIndexed(matches) { index, entry ->
                                NiraCardRow(
                                    title = entry.title,
                                    isTopRow = index == 0,
                                    isBottomRow = index == matches.lastIndex,
                                    showDivider = index != matches.lastIndex,
                                    minRowHeight = 56.dp,
                                    dividerIndent = 16.dp,
                                    onClick = { openSearchResult(entry) },
                                    subtitle = {
                                        Text(
                                            listOf(entry.pageTitle, entry.summary).filter { it.isNotBlank() }.joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Apply background color for AMOLED mode
        val bgColor = com.prirai.android.nira.settings.fragment.settingsColorScheme(this).surface.toArgb()
        window.decorView.setBackgroundColor(bgColor)
        findViewById<View>(R.id.settings_root)?.setBackgroundColor(bgColor)
        findViewById<View>(R.id.container)?.setBackgroundColor(bgColor)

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

        findViewById<View>(R.id.settings_root)?.applyPersistentInsets()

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
        const val EXTRA_SCROLL_TO = "scroll_to_key"
    }
}
