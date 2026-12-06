package com.prirai.android.nira.webapp

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import com.prirai.android.nira.downloads.DownloadService
import com.prirai.android.nira.downloads.DownloadsDialogFragment
import com.prirai.android.nira.preferences.UserPreferences
import mozilla.components.support.ktx.android.content.share
import mozilla.components.browser.state.action.CustomTabListAction
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.state.createCustomTab
import mozilla.components.feature.downloads.DownloadsFeature
import mozilla.components.feature.downloads.manager.FetchDownloadManager
import mozilla.components.feature.prompts.PromptFeature
import mozilla.components.feature.session.SessionFeature
import mozilla.components.feature.sitepermissions.SitePermissionsFeature
import mozilla.components.support.utils.DefaultDownloadFileUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.integration.ContextMenuIntegration
import kotlinx.coroutines.launch
import mozilla.components.browser.engine.gecko.GeckoEngineView
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.window.WindowRequest
import mozilla.components.support.base.feature.ViewBoundFeatureWrapper
import mozilla.components.feature.app.links.AppLinksFeature
import mozilla.components.feature.search.SearchFeature
import androidx.core.net.toUri
import android.os.Build
import android.view.ViewStub
import androidx.core.view.OnApplyWindowInsetsListener
import com.prirai.android.nira.addons.WebExtensionPromptFeature
import com.prirai.android.nira.integration.FindInPageIntegration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mozilla.components.browser.state.selector.findCustomTab
import mozilla.components.feature.media.fullscreen.MediaSessionFullscreenFeature
import mozilla.components.feature.session.FullScreenFeature
import mozilla.components.feature.session.PictureInPictureFeature
import mozilla.components.feature.session.SwipeRefreshFeature
import mozilla.components.support.ktx.android.view.enterImmersiveMode
import mozilla.components.support.ktx.android.view.exitImmersiveMode
import mozilla.components.ui.widgets.VerticalSwipeRefreshLayout
import mozilla.components.feature.addons.Addon

/**
 * Fragment for displaying PWA content in fullscreen mode
 * No toolbar, no URL bar, just pure web content
 */
class WebAppFragment : Fragment(), EngineSession.Observer, mozilla.components.support.base.feature.ActivityResultHandler {

    companion object {
        private const val ARG_WEB_APP_URL = "web_app_url"
        private const val ARG_PROFILE_ID = "profile_id"
        private const val REQUEST_CODE_DOWNLOAD_PERMISSIONS = 1
        private const val REQUEST_CODE_PROMPT_PERMISSIONS = 2
        private const val REQUEST_CODE_APP_PERMISSIONS = 3

        fun newInstance(url: String, profileId: String = "default"): WebAppFragment {
            return WebAppFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_WEB_APP_URL, url)
                    putString(ARG_PROFILE_ID, profileId)
                }
            }
        }
    }

    private lateinit var engineView: GeckoEngineView
    private var engineSession: EngineSession? = null
    private var profileId: String = "default"
    private var startUrl: String? = null
    private var canGoBack: Boolean = false
    private val contextMenuIntegration = ViewBoundFeatureWrapper<ContextMenuIntegration>()
    private val sessionFeature = ViewBoundFeatureWrapper<SessionFeature>()
    private val appLinksFeature = ViewBoundFeatureWrapper<AppLinksFeature>()
    private val searchFeature = ViewBoundFeatureWrapper<SearchFeature>()
    private val downloadsFeature = ViewBoundFeatureWrapper<DownloadsFeature>()
    private val promptsFeature = ViewBoundFeatureWrapper<PromptFeature>()
    private val sitePermissionsFeature = ViewBoundFeatureWrapper<SitePermissionsFeature>()
    private val fullScreenFeature = ViewBoundFeatureWrapper<FullScreenFeature>()
    private val mediaFullscreenFeature = ViewBoundFeatureWrapper<MediaSessionFullscreenFeature>()
    private val swipeRefreshFeature = ViewBoundFeatureWrapper<SwipeRefreshFeature>()
    private val findInPageIntegration = ViewBoundFeatureWrapper<FindInPageIntegration>()
    private val webExtensionPromptFeature = ViewBoundFeatureWrapper<WebExtensionPromptFeature>()
    private var pipFeature: PictureInPictureFeature? = null
    private var overlayView: View? = null
    private var storeTabId: String? = null
    private val overlayTabId = androidx.compose.runtime.mutableStateOf<String?>(null)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_webapp, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        engineView = view.findViewById(R.id.engineView)

        (view as ViewGroup).addView(
            androidx.compose.ui.platform.ComposeView(requireContext()).apply {
                overlayView = this
                setViewCompositionStrategy(
                    androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
                )
                setContent {
                    val prefs = UserPreferences(requireContext())
                    com.prirai.android.nira.ui.theme.NiraTheme(
                        darkTheme = com.prirai.android.nira.theme.ThemeManager.isDarkMode(requireContext()),
                        amoledMode = prefs.amoledMode,
                        dynamicColor = prefs.dynamicColors,
                    ) {
                        WebAppOverlay(
                            tabId = overlayTabId.value,
                            onBack = { engineSession?.goBack() },
                            onForward = { engineSession?.goForward() },
                            onShare = { url, title ->
                                requireContext().share(url, title ?: "")
                            },
                            onRefresh = { storeTabId?.let { requireContext().components.sessionUseCases.reload(it) } },
                            onFindInPage = { findInPageIntegration.get()?.launch() },
                            onExtensions = {
                                com.prirai.android.nira.addons.ExtensionsBottomSheetFragment.newInstance()
                                    .show(parentFragmentManager, com.prirai.android.nira.addons.ExtensionsBottomSheetFragment.TAG)
                            },
                        )
                    }
                }
            },
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.TOP
            )
        )
        
        // Get URL and profile from arguments
        val url = arguments?.getString(ARG_WEB_APP_URL)
        profileId = arguments?.getString(ARG_PROFILE_ID) ?: "default"
        startUrl = url
        
        if (url.isNullOrEmpty()) {
            activity?.finish()
            return
        }
        
        
        // Create a session with the specified profile context
        lifecycleScope.launch {
            try {
                val engine = requireContext().components.engine
                val contextId = BrowserProfile.contextIdFor(profileId)
                
                engineSession = engine.createSession(private = false, contextId = contextId)
                
                // Extract domain from URL
                val webappDomain = try {
                    java.net.URL(url).host
                } catch (e: Exception) {
                    url
                }
                
                // Register this session with the request interceptor
                requireContext().components.appRequestInterceptor.registerWebAppSession(
                    engineSession!!,
                    webappDomain,
                    profileId
                )
                
                // Register as observer to track navigation
                engineSession?.register(this@WebAppFragment)
                // Lets extensions (tabs.query / popups) treat this window as the active tab.
                engineSession?.markActiveForWebExtensions(true)
                
                // Register the PWA as a custom tab (never shown in the tab list) so store-driven
                // features (downloads, prompts, permissions) work like in custom tabs.
                val components = requireContext().components
                val tab = createCustomTab(url).copy(contextId = contextId)
                storeTabId = tab.id
                overlayTabId.value = tab.id
                components.store.dispatch(CustomTabListAction.AddCustomTabAction(tab))
                components.store.dispatch(EngineAction.LinkEngineSessionAction(tab.id, engineSession!!))
                setupStoreFeatures(view, tab.id)
                setupContextMenu(view, tab.id)
                        
            } catch (e: Exception) {
                android.util.Log.e("WebAppManager", "Failed to start web app", e)
                activity?.finish()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        engineSession?.markActiveForWebExtensions(true)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        engineSession?.let {
            try {
                requireContext().components.appRequestInterceptor.unregisterWebAppSession(it)
            } catch (e: Exception) {
                // Context might be detached
            }
        }
        engineSession?.unregister(this)
        storeTabId?.let { requireContext().components.store.dispatch(CustomTabListAction.RemoveCustomTabAction(it)) }
        storeTabId = null
        engineView.setActivityContext(null)
        engineView.release()
        engineSession?.close()
        engineSession = null
    }

    private fun setupStoreFeatures(view: View, tabId: String) {
        val components = requireContext().components
        val appContext = requireContext().applicationContext

        sessionFeature.set(
            feature = SessionFeature(
                components.store,
                components.sessionUseCases.goBack,
                components.sessionUseCases.goForward,
                engineView,
                tabId
            ),
            owner = viewLifecycleOwner,
            view = view
        )

        downloadsFeature.set(
            feature = DownloadsFeature(
                appContext,
                store = components.store,
                useCases = components.downloadsUseCases,
                fragmentManager = parentFragmentManager,
                shouldForwardToThirdParties = { UserPreferences(requireContext()).promptExternalDownloader },
                customFirstPartyDownloadDialog = { state, duplicate, positive, negative, openFile ->
                    com.prirai.android.nira.downloads.NiraDownloadPrompt.show(activity, state, duplicate, positive, negative, openFile)
                },
                downloadFileUtils = DefaultDownloadFileUtils(
                    context = appContext,
                    downloadLocation = {
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
                    }
                ),
                downloadManager = FetchDownloadManager(
                    appContext,
                    components.store,
                    DownloadService::class,
                    notificationsDelegate = components.notificationsDelegate
                ),
                tabId = tabId,
                onNeedToRequestPermissions = { permissions ->
                    requestPermissions(permissions, REQUEST_CODE_DOWNLOAD_PERMISSIONS)
                }
            ),
            owner = viewLifecycleOwner,
            view = view
        )
        DownloadsDialogFragment.showOnNewDownloads(this)


        engineView.selectionActionDelegate =
            com.prirai.android.nira.integration.CustomSurfaceSupport
                .selectionDelegate(requireActivity(), components.store, tabId)
        engineView.setActivityContext(
            mozilla.components.support.locale.ActivityContextWrapper.getOriginalContext(requireActivity())
        )
        searchFeature.set(
            feature = com.prirai.android.nira.integration.CustomSurfaceSupport
                .searchFeature(requireActivity(), components.store, tabId),
            owner = viewLifecycleOwner,
            view = view
        )

        appLinksFeature.set(
            feature = AppLinksFeature(
                requireContext(),
                store = components.store,
                sessionId = tabId,
                fragmentManager = parentFragmentManager,
                launchInApp = { UserPreferences(requireContext()).shouldLaunchInApp(isCustomTab = true) },
                shouldPrompt = { UserPreferences(requireContext()).shouldPromptOpenInApp() },
                alwaysOpenCheckboxAction = {
                    UserPreferences(requireContext()).openLinksInApps = UserPreferences.OPEN_LINKS_ALWAYS
                },
                loadUrlUseCase = components.sessionUseCases.loadUrl
            ),
            owner = viewLifecycleOwner,
            view = view
        )

        promptsFeature.set(
            feature = PromptFeature(
                fragment = this,
                store = components.store,
                customTabId = tabId,
                tabsUseCases = components.tabsUseCases,
                fragmentManager = parentFragmentManager,
                fileUploadsDirCleaner = components.fileUploadsDirCleaner,
                onNeedToRequestPermissions = { permissions ->
                    requestPermissions(permissions, REQUEST_CODE_PROMPT_PERMISSIONS)
                }
            ),
            owner = viewLifecycleOwner,
            view = view
        )

        setupBrowserFeatures(view, tabId)

        sitePermissionsFeature.set(
            feature = SitePermissionsFeature(
                context = requireContext(),
                storage = components.permissionStorage,
                fragmentManager = parentFragmentManager,
                promptsStyling = SitePermissionsFeature.PromptsStyling(
                    gravity = Gravity.CENTER,
                    shouldWidthMatchParent = true,
                ),
                dialogConfig = SitePermissionsFeature.DialogConfig(shouldPreselectDoNotAskAgain = true),
                sessionId = tabId,
                onNeedToRequestPermissions = { permissions ->
                    requestPermissions(permissions, REQUEST_CODE_APP_PERMISSIONS)
                },
                onShouldShowRequestPermissionRationale = { shouldShowRequestPermissionRationale(it) },
                store = components.store,
                coroutineScope = viewLifecycleOwner.lifecycleScope
            ),
            owner = viewLifecycleOwner,
            view = view
        )
    }

    private fun setupBrowserFeatures(view: View, tabId: String) {
        val components = requireContext().components
        val store = components.store

        fullScreenFeature.set(
            feature = FullScreenFeature(
                store,
                components.sessionUseCases,
                tabId,
                ::viewportFitChange,
                ::fullScreenChanged,
            ),
            owner = viewLifecycleOwner,
            view = view
        )

        mediaFullscreenFeature.set(
            feature = MediaSessionFullscreenFeature(requireActivity(), store, tabId),
            owner = viewLifecycleOwner,
            view = view
        )

        pipFeature = PictureInPictureFeature(store = store, activity = requireActivity(), tabId = tabId)

        val swipeRefresh = view.findViewById<VerticalSwipeRefreshLayout>(R.id.swipeRefresh)
        swipeRefresh.isEnabled = UserPreferences(requireContext()).swipeToRefresh
        if (swipeRefresh.isEnabled) {
            swipeRefreshFeature.set(
                feature = SwipeRefreshFeature(store, components.sessionUseCases.reload, swipeRefresh, {}, tabId),
                owner = viewLifecycleOwner,
                view = view
            )
        }

        view.findViewById<ViewStub>(R.id.stubFindInPage)?.let { stub ->
            findInPageIntegration.set(
                feature = FindInPageIntegration(
                    store = store,
                    sessionId = tabId,
                    stub = stub,
                    engineView = engineView,
                    toolbarInfo = FindInPageIntegration.ToolbarInfo(
                        // Only its height is read, so size a detached view like the find bar.
                        toolbar = View(requireContext()).apply {
                            layout(0, 0, 0, resources.getDimensionPixelSize(R.dimen.browser_toolbar_height))
                        },
                        isToolbarDynamic = false,
                        isToolbarPlacedAtTop = false,
                    ),
                    prepareLayout = {},
                    restorePreviousLayout = {},
                ),
                owner = viewLifecycleOwner,
                view = view
            )
        }

        webExtensionPromptFeature.set(
            feature = WebExtensionPromptFeature(
                store = store,
                provideAddons = {
                    withContext(Dispatchers.IO) { components.addonManager.getAddons(allowCache = false) }
                },
                context = requireContext(),
                fragmentManager = parentFragmentManager,
                onLinkClicked = { url, _ -> openInCustomTab(url, profileId) },
                view = view,
            ),
            owner = viewLifecycleOwner,
            view = view
        )
    }

    private fun viewportFitChange(layoutInDisplayCutoutMode: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            activity?.window?.let { window ->
                window.attributes = window.attributes.also { it.layoutInDisplayCutoutMode = layoutInDisplayCutoutMode }
            }
        }
    }

    private fun fullScreenChanged(inFullScreen: Boolean) {
        val activity = activity ?: return
        if (inFullScreen) {
            findInPageIntegration.onBackPressed()
            activity.enterImmersiveMode(
                setOnApplyWindowInsetsListener = { key: String, listener: OnApplyWindowInsetsListener ->
                    engineView.addWindowInsetsListener(key, listener)
                },
            )
        } else {
            activity.exitImmersiveMode(
                unregisterOnApplyWindowInsetsListener = engineView::removeWindowInsetsListener,
            )
        }
        overlayView?.visibility = if (inFullScreen) View.GONE else View.VISIBLE
    }

    override fun onPictureInPictureModeChanged(enabled: Boolean) {
        super.onPictureInPictureModeChanged(enabled)
        pipFeature?.onPictureInPictureModeChanged(enabled)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        // Fragment-launched requests arrive here with the request code already decoded.
        if (promptsFeature.get()?.onActivityResult(requestCode, data, resultCode) != true) {
            @Suppress("DEPRECATION")
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onActivityResult(requestCode: Int, data: Intent?, resultCode: Int): Boolean =
        promptsFeature.get()?.onActivityResult(requestCode, data, resultCode) ?: false

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        when (requestCode) {
            REQUEST_CODE_DOWNLOAD_PERMISSIONS -> downloadsFeature.get()?.onPermissionsResult(permissions, grantResults)
            REQUEST_CODE_PROMPT_PERMISSIONS -> promptsFeature.get()?.onPermissionsResult(permissions, grantResults)
            REQUEST_CODE_APP_PERMISSIONS -> sitePermissionsFeature.get()?.onPermissionsResult(permissions, grantResults)
        }
    }
    
    override fun onWindowRequest(windowRequest: WindowRequest) {
        // Handle new window requests (e.g., target="_blank" links)
        when (windowRequest.type) {
            WindowRequest.Type.OPEN -> {
                // External link - open in custom tab with same profile
                openInCustomTab(windowRequest.url, profileId)
                // Consume the request
                windowRequest.prepare()
                windowRequest.start()
            }
            WindowRequest.Type.CLOSE -> {
                // Close request - ignore for webapps
            }
        }
    }

    override fun onNavigationStateChange(canGoBack: Boolean?, canGoForward: Boolean?) {
        // Track navigation state
        canGoBack?.let { this.canGoBack = it }
    }

    fun onHomePressed(): Boolean = pipFeature?.onHomePressed() ?: false

    fun handleBackPressed(): Boolean {
        if (findInPageIntegration.onBackPressed()) return true
        if (fullScreenFeature.onBackPressed()) return true
        if (promptsFeature.onBackPressed()) return true
        // Check if we can go back in navigation history
        val session = engineSession ?: return false
        
        // Use tracked canGoBack state
        return if (this.canGoBack) {
            session.goBack()
            true
        } else {
            // No history to go back to - let the activity close the webapp
            false
        }
    }
    
    /**
     * Initializes context menu integration for PWA to allow long-press actions on links.
     * Provides options like copy link, share, open in new tab, save image, etc.
     */
    private fun setupContextMenu(view: View, tabId: String) {
        val components = requireContext().components
        
        contextMenuIntegration.set(
            feature = ContextMenuIntegration(
                context = requireContext(),
                fragmentManager = parentFragmentManager,
                browserStore = components.store,
                tabsUseCases = components.tabsUseCases,
                contextMenuUseCases = components.contextMenuUseCases,
                parentView = view,
                sessionId = tabId,
                engineView = engineView
            ),
            owner = this,
            view = view
        )
    }
    
    /**
     * Adjusts engine view bottom padding when keyboard appears to prevent content overlap.
     * Uses WindowInsets to detect keyboard visibility and automatically adjust layout.
     */
    private fun openInCustomTab(url: String, profileId: String) {
        try {
            val customTabIntent = androidx.browser.customtabs.CustomTabsIntent.Builder().build()
            customTabIntent.intent.putExtra("PROFILE_ID", profileId)
            // Target Nira specifically so the custom tab inherits the correct profile context
            customTabIntent.intent.setPackage(requireContext().packageName)
            customTabIntent.launchUrl(requireContext(), url.toUri())
        } catch (e: Exception) {
            // Fallback: open in default system browser
            try {
                val fallbackIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri())
                startActivity(fallbackIntent)
            } catch (ex: Exception) {
                // Ignore if no browser available
            }
        }
    }
    
    private fun openInBrowser(url: String, profileId: String) {
        try {
            val intent = android.content.Intent(requireContext(), com.prirai.android.nira.BrowserActivity::class.java)
            intent.action = android.content.Intent.ACTION_VIEW
            intent.data = url.toUri()
            intent.putExtra("PROFILE_ID", profileId)
            startActivity(intent)
        } catch (e: Exception) {
            // Fallback: open in default system browser
            try {
                val fallbackIntent = android.content.Intent(android.content.Intent.ACTION_VIEW,
                    url.toUri())
                startActivity(fallbackIntent)
            } catch (ex: Exception) {
                // Ignore if no browser available
            }
        }
    }

}
