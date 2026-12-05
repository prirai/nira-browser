package com.prirai.android.nira.request

// import com.prirai.android.nira.browser.home.HomeFragmentDirections // Removed - using BrowserFragment for homepage
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat.startActivity
import androidx.core.net.toUri
import androidx.navigation.NavController
import com.prirai.android.nira.addons.AddonsActivity
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.preferences.UserPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.toArgb
import com.prirai.android.nira.ui.theme.tintedForProfile
import mozilla.components.browser.errorpages.ErrorPages
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.request.ErrorType
import mozilla.components.concept.engine.request.RequestInterceptor
import mozilla.components.concept.engine.request.RequestInterceptor.InterceptionResponse
import mozilla.components.browser.state.selector.selectedTab
import java.lang.ref.WeakReference


class AppRequestInterceptor(val context: Context) : RequestInterceptor {

    private var navController: WeakReference<NavController>? = null
    private val webappSessions = mutableMapOf<EngineSession, Pair<String, String>>() // session -> (domain, profileId)

    /**
     * Installed lazily by [Components.fxaAuthFeature] to intercept the Firefox Accounts
     * OAuth redirect and complete the authentication flow.
     */
    var fxaInterceptor: RequestInterceptor? = null

    fun setNavController(navController: NavController) {
        this.navController = WeakReference(navController)
    }
    
    fun registerWebAppSession(session: EngineSession, domain: String, profileId: String) {
        webappSessions[session] = domain to profileId
    }
    
    fun unregisterWebAppSession(session: EngineSession) {
        webappSessions.remove(session)
    }

    override fun onLoadRequest(
        engineSession: EngineSession,
        uri: String,
        lastUri: String?,
        hasUserGesture: Boolean,
        isSameDomain: Boolean,
        isRedirect: Boolean,
        isDirectNavigation: Boolean,
        isSubframeRequest: Boolean
    ): InterceptionResponse? {
        if (uri.startsWith("https://accounts.firefox.com")) {
            Log.d("FxaAuth", "onLoadRequest: url=$uri fxaInterceptorNull=${fxaInterceptor == null}")
        }
        // Let the FxA interceptor handle the OAuth redirect first.
        fxaInterceptor?.onLoadRequest(
            engineSession, uri, lastUri, hasUserGesture, isSameDomain,
            isRedirect, isDirectNavigation, isSubframeRequest
        )?.let { return it }

        if (uri.startsWith(GAME_URL)) {
            context.startActivity(
                android.content.Intent(context, com.prirai.android.nira.game.Game2048Activity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return InterceptionResponse.Deny
        }

        if (uri.startsWith("magnet:", ignoreCase = true)) {
            com.prirai.android.nira.torrent.TorrentAddActivity.launch(context, uri)
            return InterceptionResponse.Deny
        }

        // Handle homepage type preference
        if (uri == "about:homepage" || uri == "about:blank") {
            val prefs = UserPreferences(context)
            return when (prefs.homepageType) {
                com.prirai.android.nira.settings.HomepageChoice.BLANK_PAGE.ordinal -> {
                    // Blank page - load about:blank
                    if (uri != "about:blank") {
                        InterceptionResponse.Url("about:blank")
                    } else {
                        null
                    }
                }
                else -> {
                    // VIEW and ONLY_SEARCH_BAR modes - use about:homepage (default)
                    if (uri == "about:blank") {
                        InterceptionResponse.Url("about:homepage")
                    } else {
                        null
                    }
                }
            }
        }
        
        // Check if this is a webapp session
        webappSessions[engineSession]?.let { (webappDomain, profileId) ->
            // Handle webapp external navigation
            // Only block if it's NOT a subframe (like iframes, ads, etc)
            if (!isSubframeRequest) {
                val newDomain = try {
                    java.net.URL(uri).host
                } catch (e: Exception) {
                    null
                }
                
                // If navigating to different domain, open in browser
                if (newDomain != null && newDomain != webappDomain) {
                    openInBrowser(uri, profileId)
                    return InterceptionResponse.Deny
                }
            }
        }
        
        // Links to a site with an installed web app open in that app, unless we're already in one.
        if (!isSubframeRequest && webappSessions[engineSession] == null && (isDirectNavigation || !isSameDomain)) {
            com.prirai.android.nira.webapp.WebAppLinkRouter.matchUnclaimed(context, uri)?.let { app ->
                com.prirai.android.nira.webapp.WebAppLinkRouter.launch(context, app, uri)
                return InterceptionResponse.Deny
            }
        }

        // Handle custom nira:// scheme for homepage interactions
        if (uri.startsWith("nira://")) {
            handleCustomScheme(uri)
            return InterceptionResponse.Deny
        }
        
        interceptXpiUrl(uri, hasUserGesture)?.let { response ->
            return response
        }

       var response = context.components.appLinksInterceptor.onLoadRequest(
           engineSession, uri, lastUri, hasUserGesture, isSameDomain, isRedirect,
           isDirectNavigation, isSubframeRequest
       )

        if (response == null && !isDirectNavigation) {
            response = context.components.webAppInterceptor.onLoadRequest(
                engineSession, uri, lastUri, hasUserGesture, isSameDomain, isRedirect,
                false, isSubframeRequest
            )
        }

        return response
    }
    
    private fun handleCustomScheme(uri: String) {
        when {
            uri.startsWith("nira://search?q=") -> {
                val query = uri.substringAfter("q=")
                val decodedQuery = java.net.URLDecoder.decode(query, "UTF-8")
                // BUG FIX: The previous implementation called
                //   tabsUseCases.addTab(decodedQuery, selectTab = true)
                // which treats `decodedQuery` as a URL. When the query is a
                // free-form phrase like "how to bake bread", GeckoView normalises
                // it to "http://how%20to%20bake%20bread/", records that garbage
                // URL as a VisitInfo in PlacesHistoryStorage, then fails to
                // load. Route through the search use cases instead,
                // which resolve the current default engine (with correct
                // `{searchTerms}` template - see SearchEngineList) and only
                // loads a real result URL.
                //
                // Chrome parity: the new tab is created at the new tab page
                // first (about:homepage), so it becomes the tab's first
                // engine history entry - the long-press back popup then
                // lists "New Tab" and back gestures walk down to it as a
                // real navigation (with the tab pill staying in sync).
                val isPrivate =
                    context.components.store.state.selectedTab?.content?.private ?: false
                com.prirai.android.nira.browser.tabs.NewTabCreator.createHomeTabAndLoad(
                    context, isPrivate
                ) {
                    context.components.searchUseCases.defaultSearch.invoke(decodedQuery)
                }
            }
            uri == "nira://focus-search" -> {
                // Navigation to search dialog will be handled by navController
                navController?.get()?.let { nav ->
                    try {
                        // Import necessary navigation directions if available
                        // This would need to be adjusted based on your navigation setup
                    } catch (e: Exception) {
                        // Fallback: do nothing
                    }
                }
            }
            uri.startsWith("nira://delete-shortcut?") -> {
                // Parse URL parameter
                val params = uri.toUri()
                val shortcutId = params.getQueryParameter("id")?.toLongOrNull()
                
                if (shortcutId != null) {
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            context.components.shortcutsRepository.deleteById(shortcutId)

                            // Reload the page to reflect changes
                            CoroutineScope(Dispatchers.Main).launch {
                                context.components.sessionUseCases.reload()
                            }
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
            }
        }
    }

    override fun onErrorRequest(
        session: EngineSession,
        errorType: ErrorType,
        uri: String?
    ): RequestInterceptor.ErrorResponse {
        val riskLevel = getErrorCategory(errorType)

        // Skip interception for about:homepage - just return the default error page
        if (uri == "about:homepage") {
            return RequestInterceptor.ErrorResponse(uri)
        }

        val errorPageUri = ErrorPages.createUrlEncodedErrorPage(
            context = context,
            errorType = errorType,
            uri = uri,
            htmlResource = riskLevel.htmlRes
        )

        return RequestInterceptor.ErrorResponse(errorPageUri + themeQuery() + (uri?.let { "&nu=${android.net.Uri.encode(it)}" } ?: ""))
    }

    /** The app's current Material 3 palette as query params, read by `nira_theme.js` on the error pages. */
    fun themeQuery(): String = try {
        val dark = com.prirai.android.nira.theme.ThemeManager.isDarkMode(context)
        val base = com.prirai.android.nira.ui.theme.niraBaseColorScheme(
            context,
            dark,
            com.prirai.android.nira.theme.ThemeManager.isAmoledActive(context),
            com.prirai.android.nira.theme.ThemeManager.shouldUseDynamicColors(context),
        )
        val manager = com.prirai.android.nira.browser.profile.ProfileManager.getInstance(context)
        val profile = if (manager.isPrivateMode()) {
            com.prirai.android.nira.ui.theme.ProfileTheme.PRIVATE
        } else {
            com.prirai.android.nira.ui.theme.ProfileTheme.themeProfile(manager)
        }
        val scheme = base.tintedForProfile(profile)
        fun hex(c: androidx.compose.ui.graphics.Color) = "%06X".format(c.toArgb() and 0xFFFFFF)
        "&nd=${if (dark) 1 else 0}" +
            "&nbg=${hex(scheme.surface)}&nfg=${hex(scheme.onSurface)}&nfv=${hex(scheme.onSurfaceVariant)}" +
            "&npr=${hex(scheme.primary)}&nop=${hex(scheme.onPrimary)}" +
            "&npc=${hex(scheme.primaryContainer)}&nopc=${hex(scheme.onPrimaryContainer)}" +
            "&nsc=${hex(scheme.secondaryContainer)}&nosc=${hex(scheme.onSecondaryContainer)}" +
            "&ntc=${hex(scheme.tertiaryContainer)}&notc=${hex(scheme.onTertiaryContainer)}" +
            "&nsh=${hex(scheme.surfaceContainerHigh)}&nol=${hex(scheme.outlineVariant)}"
    } catch (t: Throwable) {
        Log.w("AppRequestInterceptor", "error page theme unavailable", t)
        ""
    }
    
    private fun openInBrowser(url: String, profileId: String) {
        try {
            // Open URL in a new tab in the main browser
            // Profile switching needs to be done through the BrowserActivity's browsingModeManager
            CoroutineScope(Dispatchers.Main).launch {
                val contextId = com.prirai.android.nira.browser.profile.BrowserProfile
                    .contextIdFor(profileId, isPrivate = false)
                context.components.tabsUseCases.addTab(url, selectTab = true, contextId = contextId)
                
                // Bring the main browser to foreground
                val intent = Intent(context, com.prirai.android.nira.BrowserActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                }
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun interceptXpiUrl(
        uri: String,
        hasUserGesture: Boolean
    ): InterceptionResponse? {
        if (hasUserGesture && uri.startsWith("https://addons.mozilla.org") && !UserPreferences(
                context
            ).customAddonCollection) {

            val matchResult = "https://addons.mozilla.org/firefox/downloads/file/([^\\s]+)/([^\\s]+\\.xpi)".toRegex().matchEntire(uri)
            if (matchResult != null) {

                matchResult.groupValues.getOrNull(1)?.let { addonId ->
                    val intent = Intent(context, AddonsActivity::class.java)
                    intent.putExtra("ADDON_ID", addonId)
                    intent.putExtra("ADDON_URL", uri)
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    startActivity(context, intent, null)

                    return InterceptionResponse.Deny
                }
            }
        }

        // In all other case we let the original request proceed.
        return null
    }

    private fun getErrorCategory(errorType: ErrorType): ErrorCategory = when (errorType) {
        ErrorType.UNKNOWN,
        ErrorType.ERROR_CORRUPTED_CONTENT,
        ErrorType.ERROR_CONTENT_CRASHED,
        ErrorType.ERROR_CONNECTION_REFUSED,
        ErrorType.ERROR_NO_INTERNET,
        ErrorType.ERROR_NET_INTERRUPT,
        ErrorType.ERROR_NET_TIMEOUT,
        ErrorType.ERROR_NET_RESET,
        ErrorType.ERROR_UNSAFE_CONTENT_TYPE,
        ErrorType.ERROR_REDIRECT_LOOP,
        ErrorType.ERROR_INVALID_CONTENT_ENCODING,
        ErrorType.ERROR_MALFORMED_URI,
        ErrorType.ERROR_FILE_NOT_FOUND,
        ErrorType.ERROR_FILE_ACCESS_DENIED,
        ErrorType.ERROR_PROXY_CONNECTION_REFUSED,
        ErrorType.ERROR_OFFLINE,
        ErrorType.ERROR_UNKNOWN_HOST,
        ErrorType.ERROR_UNKNOWN_SOCKET_TYPE,
        ErrorType.ERROR_UNKNOWN_PROXY_HOST,
        ErrorType.ERROR_HTTPS_ONLY,
        ErrorType.ERROR_LOCAL_NETWORK_ACCESS_DENIED,
        ErrorType.ERROR_UNKNOWN_PROTOCOL -> ErrorCategory.Network

        ErrorType.ERROR_SECURITY_BAD_CERT,
        ErrorType.ERROR_SECURITY_SSL,
        ErrorType.ERROR_BAD_HSTS_CERT,
        ErrorType.ERROR_PORT_BLOCKED -> ErrorCategory.SSL

        ErrorType.ERROR_SAFEBROWSING_HARMFUL_URI,
        ErrorType.ERROR_SAFEBROWSING_PHISHING_URI,
        ErrorType.ERROR_SAFEBROWSING_MALWARE_URI,
        ErrorType.ERROR_SAFEBROWSING_UNWANTED_URI,
        ErrorType.ERROR_HARMFULADDON_URI -> ErrorCategory.Malware
    }

    internal enum class ErrorCategory(val htmlRes: String) {
        Network(NETWORK_ERROR_PAGE),
        SSL(SSL_ERROR_PAGE),
        Malware(MALWARE_ERROR_PAGE),
    }


    // REMOVED: generateHomepageHtml() - Replaced by homepage.html in assets
    // This function is no longer used - about:homepage now loads from assets/homepage.html

    

    /**
     * Handles cross-domain link clicks by creating new tabs instead of navigating current tab.
     * Same-domain links navigate in current tab, cross-domain links create new grouped tabs.
     */
    private fun handleCrossDomainLinkInterception(
        engineSession: EngineSession,
        newUri: String,
        lastUri: String?
    ): Boolean {
        // Skip internal URLs
        if (newUri.startsWith("about:") || 
            newUri.startsWith("chrome:") || 
            newUri.startsWith("file:") ||
            newUri.isBlank() ||
            lastUri.isNullOrBlank()) {
            return false
        }
        
        try {
            val store = context.components.store
            val currentTab = store.state.tabs.find { tab ->
                tab.engineState.engineSession == engineSession
            }
            
            if (currentTab != null) {
                val currentDomain = extractDomain(lastUri)
                val targetDomain = extractDomain(newUri)
                
                
                // If domains are different, open in new tab and group
                if (currentDomain != targetDomain && 
                    currentDomain != "unknown" && 
                    targetDomain != "unknown") {
                    
                    
                    // Create new tab for cross-domain link
                    CoroutineScope(Dispatchers.Main).launch {
                        try {
                            val tabsUseCases = context.components.tabsUseCases
                            val tabGroupManager = context.components.tabGroupManager
                            
                            val newTabId = tabsUseCases.addTab.invoke(
                                url = newUri,
                                selectTab = true,
                                source = mozilla.components.browser.state.state.SessionState.Source.Internal.UserEntered
                            )
                            
                            // Group with source tab
                            tabGroupManager.handleNewTabFromLink(
                                newTabId = newTabId,
                                newTabUrl = newUri,
                                sourceTabId = currentTab.id,
                                sourceTabUrl = lastUri
                            )

                        } catch (e: Exception) {
                            // Non-fatal: auto-grouping the newly opened cross-
                            // domain tab failed. The tab itself is still open
                            // and usable.
                            android.util.Log.w("AppRequestInterceptor", "Cross-domain auto-group failed", e)
                        }
                    }

                    // Return true to deny the original navigation (prevent same-tab navigation)
                    return true
                } else {
                    // Same domain - allow normal navigation in current tab
                    return false
                }
            }
        } catch (e: Exception) {
            // If the cross-domain heuristic itself throws, fall back to letting
            // the engine handle the navigation normally.
            android.util.Log.w("AppRequestInterceptor", "Cross-domain heuristic failed", e)
        }

        return false
    }

    /**
     * Extract domain from URL for comparison.
     */
    private fun extractDomain(url: String): String {
        return try {
            url.toUri().host?.replace("www.", "") ?: "unknown"
        } catch (e: Exception) {
            "unknown"
        }
    }

    companion object {
        /** Linked from the error page; never loaded, the interceptor opens the native game instead. */
        const val GAME_URL = "http://2048.nira.invalid/"
        internal const val NETWORK_ERROR_PAGE = "network_error_page.html"
        internal const val SSL_ERROR_PAGE = "ssl_error_page.html"
        internal const val MALWARE_ERROR_PAGE = "malware_error_page.html"
    }
}
