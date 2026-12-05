package com.prirai.android.nira.webapp

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.prirai.android.nira.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mozilla.components.feature.pwa.ext.getWebAppManifest
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.ext.enableEdgeToEdgeMode

/**
 * Activity for Progressive Web Apps (PWAs) - Fullscreen, no browser chrome
 * Provides a native app experience for installed web apps
 */
class WebAppActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_WEB_APP_URL = "extra_web_app_url"
        const val EXTRA_WEB_APP_MANIFEST = "extra_web_app_manifest"
    }

    private var notificationPermissionCallback: ((Boolean) -> Unit)? = null

    private val requestNotificationPermissionLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            notificationPermissionCallback?.invoke(isGranted)
            notificationPermissionCallback = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_webapp)

        // Extension popups opened from the overlay need a host in this window too.
        lifecycle.addObserver(
            mozilla.components.support.webextensions.WebExtensionPopupObserver(components.store, ::openExtensionPopup)
        )

        // Configure system bars
        setupSystemBars()

        // Extract URL from intent
        val url = extractUrlFromIntent(intent)

        if (url.isNullOrEmpty()) {
            finish()
            return
        }

        // Load profile ID and setup the fragment
        lifecycleScope.launch {
            val profileId = getProfileIdForUrl(url)

            // Load web app details to set task description with icon. Use the
            // process-wide Components singleton (via `components` ext) so we
            // hit the same in-memory WebAppManager / BrowserIcons cache that
            // the install path warmed up - not a fresh Components graph.
            val webApp = (components.webAppManager.getWebAppByUrl(url) ?: WebAppLinkRouter.match(this@WebAppActivity, url))

            // Set task description with app name and icon for recents
            webApp?.let { app ->
                withContext(Dispatchers.IO) {
                    // Comprehensive icon loading with multiple fallbacks
                    val icon =
                        components.webAppManager.loadIconFromFile(app.iconUrl)
                            ?: com.prirai.android.nira.utils.FaviconLoader.loadFavicon(this@WebAppActivity, url)
                            ?: com.prirai.android.nira.utils.FaviconLoader.loadFaviconForPwa(
                                this@WebAppActivity,
                                url,
                                size = 128
                            )

                    if (icon != null) {
                        withContext(Dispatchers.Main) {
                            val taskDescription = android.app.ActivityManager.TaskDescription(app.name, icon)
                            setTaskDescription(taskDescription)
                        }
                    }
                }
            }

            // Load the web app fragment if not already added
            if (savedInstanceState == null) {
                val fragment = WebAppFragment.newInstance(url, profileId)
                supportFragmentManager.beginTransaction()
                    .replace(R.id.webapp_container, fragment)
                    .commit()
            }
        }

        // Handle back button
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val fragment = supportFragmentManager.findFragmentById(R.id.webapp_container) as? WebAppFragment
                if (fragment?.handleBackPressed() != true) {
                    finishAndRemoveTask()
                }
            }
        })
    }

    private fun openExtensionPopup(extension: mozilla.components.browser.state.state.WebExtensionState) {
        com.prirai.android.nira.addons.WebExtensionPopupFragment().apply {
            arguments = Bundle().apply { putString("web_extension_id", extension.id) }
        }.show(supportFragmentManager, "web_extension_popup")
    }

    private suspend fun getProfileIdForUrl(url: String): String = withContext(Dispatchers.IO) {
        // Lookup webapp by URL to get its profile via the shared singleton.
        val webApp = (components.webAppManager.getWebAppByUrl(url) ?: WebAppLinkRouter.match(this@WebAppActivity, url))
        webApp?.profileId ?: "default"
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        // File pickers launched by PromptFeature report back through here.
        val fragment = supportFragmentManager.findFragmentById(R.id.webapp_container) as? WebAppFragment
        if (fragment?.onActivityResult(requestCode, data, resultCode) == true) return
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)

        // Handle new URL when activity is reused
        val url = extractUrlFromIntent(intent)
        if (!url.isNullOrEmpty()) {
            // Get the correct profile for this URL asynchronously
            lifecycleScope.launch {
                val profileId = getProfileIdForUrl(url)

                val fragment = supportFragmentManager.findFragmentById(R.id.webapp_container) as? WebAppFragment
                if (fragment != null) {
                    // Update existing fragment with new URL and profile
                    val newFragment = WebAppFragment.newInstance(url, profileId)
                    supportFragmentManager.beginTransaction()
                        .replace(R.id.webapp_container, newFragment)
                        .commit()
                }
            }
        }
    }

    private fun extractUrlFromIntent(intent: Intent?): String? {
        if (intent == null) return null


        intent.getStringExtra(EXTRA_WEB_APP_URL)?.let { return it }

        intent.getWebAppManifest()?.startUrl?.let { return it }

        intent.data?.toString()?.let { return it }

        if (intent.action == Intent.ACTION_VIEW) {
            intent.dataString?.let { return it }
        }

        return null
    }

    private fun setupSystemBars() {
        // Enable edge-to-edge with standardized approach
        enableEdgeToEdgeMode()
        
        // Extract theme color from PWA manifest if available
        val manifest = intent.getWebAppManifest()
        val themeColor = manifest?.themeColor
        
        // Apply theme color to status bar if provided
        if (themeColor != null) {
            window.statusBarColor = themeColor
        }
        
        // Pad the container by the system bars only. The keyboard is left to GeckoView: resizing
        // the engine view for the IME changes the viewport and makes some pages blur the field.
        findViewById<View>(R.id.webapp_container)?.let { container ->
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(container) { v, insets ->
                val bars = insets.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                )
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
    }

    /**
     * Request notification permission for PWA notifications (Android 13+)
     *
     * @param callback Called with true if permission granted, false if denied
     */
    fun requestNotificationPermission(callback: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionCallback = callback
            requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            // Pre-Android 13, notification permission is granted by default
            callback(true)
        }
    }

}
