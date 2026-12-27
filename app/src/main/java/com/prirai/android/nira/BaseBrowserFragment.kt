package com.prirai.android.nira

// import com.prirai.android.nira.browser.home.HomeFragmentDirections // Removed - using BrowserFragment for homepage
import com.prirai.android.nira.browser.passwords.usesFirefoxPasswords
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.view.accessibility.AccessibilityManager
import androidx.annotation.CallSuper
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.view.OnApplyWindowInsetsListener
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.fragment.findNavController
import com.prirai.android.nira.addons.WebExtensionPromptFeature
import com.prirai.android.nira.browser.BrowsingMode
import com.prirai.android.nira.browser.SwipeGestureLayout
import com.prirai.android.nira.browser.home.SharedViewModel
import com.prirai.android.nira.components.toolbar.BrowserInteractor
import com.prirai.android.nira.components.toolbar.BrowserToolbarViewInteractor
import com.prirai.android.nira.components.toolbar.DefaultBrowserToolbarController
import com.prirai.android.nira.components.toolbar.DefaultBrowserToolbarMenuController
import com.prirai.android.nira.components.toolbar.ToolbarPosition
import com.prirai.android.nira.databinding.FragmentBrowserBinding
import com.prirai.android.nira.downloads.DownloadService
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.integration.ContextMenuIntegration
import com.prirai.android.nira.integration.FindInPageIntegration
import com.prirai.android.nira.integration.ReaderModeIntegration
import com.prirai.android.nira.preferences.UserPreferences
import com.prirai.android.nira.settings.HomepageChoice
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import mozilla.components.browser.state.action.ContentAction
import mozilla.components.browser.state.selector.findCustomTab
import mozilla.components.browser.state.selector.findTabOrCustomTab
import mozilla.components.browser.state.selector.findTabOrCustomTabOrSelectedTab
import mozilla.components.browser.state.selector.getNormalOrPrivateTabs
import mozilla.components.browser.state.selector.selectedTab
import mozilla.components.browser.state.state.CustomTabSessionState
import mozilla.components.browser.state.state.SessionState
import mozilla.components.browser.state.state.TabSessionState
import mozilla.components.browser.state.state.createTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.browser.thumbnails.BrowserThumbnails
import mozilla.components.feature.accounts.FxaCapability
import mozilla.components.feature.accounts.FxaWebChannelFeature
import mozilla.components.feature.addons.Addon
import mozilla.components.feature.app.links.AppLinksFeature
import mozilla.components.feature.downloads.DownloadsFeature
import mozilla.components.feature.downloads.manager.FetchDownloadManager
import mozilla.components.feature.intent.ext.EXTRA_SESSION_ID
import mozilla.components.feature.media.fullscreen.MediaSessionFullscreenFeature
import mozilla.components.feature.prompts.PromptFeature
import mozilla.components.feature.search.SearchFeature
import mozilla.components.feature.session.FullScreenFeature
import mozilla.components.feature.session.PictureInPictureFeature
import mozilla.components.feature.session.SessionFeature
import mozilla.components.feature.session.SwipeRefreshFeature
import mozilla.components.feature.sitepermissions.SitePermissionsFeature
import mozilla.components.feature.tabs.LastTabFeature
import mozilla.components.lib.state.ext.consumeFlow
import mozilla.components.support.base.feature.ActivityResultHandler
import mozilla.components.support.base.feature.PermissionsFeature
import mozilla.components.support.base.feature.UserInteractionHandler
import mozilla.components.support.base.feature.ViewBoundFeatureWrapper
import mozilla.components.support.base.log.logger.Logger.Companion.debug
import mozilla.components.support.ktx.android.view.enterImmersiveMode
import mozilla.components.support.ktx.android.view.exitImmersiveMode
import mozilla.components.browser.state.state.selectedOrDefaultSearchEngine
import mozilla.components.support.ktx.android.view.hideKeyboard
import mozilla.components.support.ktx.kotlinx.coroutines.flow.ifAnyChanged
import mozilla.components.support.locale.ActivityContextWrapper
import mozilla.components.support.utils.ext.requestInPlacePermissions
import java.lang.ref.WeakReference

/**
 * Base fragment extended by [BrowserFragment].
 * This class only contains shared code focused on the main browsing content.
 * UI code specific to the app or to custom tabs can be found in the subclasses.
 */
@ExperimentalCoroutinesApi
abstract class BaseBrowserFragment : Fragment(), UserInteractionHandler, ActivityResultHandler,
    AccessibilityManager.AccessibilityStateChangeListener {

    private lateinit var browserAnimator: BrowserAnimator

    private var _browserInteractor: BrowserToolbarViewInteractor? = null
    protected val browserInteractor: BrowserToolbarViewInteractor
        get() = _browserInteractor!!

    // Unified Toolbar System
    @VisibleForTesting
    internal var _unifiedToolbar: com.prirai.android.nira.components.toolbar.unified.UnifiedToolbar? = null

    @VisibleForTesting
    internal val unifiedToolbar: com.prirai.android.nira.components.toolbar.unified.UnifiedToolbar?
        get() = _unifiedToolbar

    protected val thumbnailsFeature = ViewBoundFeatureWrapper<BrowserThumbnails>()
    private val fxaWebChannelFeature = ViewBoundFeatureWrapper<FxaWebChannelFeature>()

    private val sessionFeature = ViewBoundFeatureWrapper<SessionFeature>()
    private val contextMenuIntegration = ViewBoundFeatureWrapper<ContextMenuIntegration>()
    private val downloadsFeature = ViewBoundFeatureWrapper<DownloadsFeature>()
    private val appLinksFeature = ViewBoundFeatureWrapper<AppLinksFeature>()
    private val promptsFeature = ViewBoundFeatureWrapper<PromptFeature>()
    private val findInPageIntegration = ViewBoundFeatureWrapper<FindInPageIntegration>()
    private val sitePermissionsFeature = ViewBoundFeatureWrapper<SitePermissionsFeature>()
    private val fullScreenFeature = ViewBoundFeatureWrapper<FullScreenFeature>()
    private val swipeRefreshFeature = ViewBoundFeatureWrapper<SwipeRefreshFeature>()
    
    // Web content position manager for toolbar and keyboard handling
    private var webContentPositionManager: com.prirai.android.nira.browser.WebContentPositionManager? = null
    private val webExtensionPromptFeature = ViewBoundFeatureWrapper<WebExtensionPromptFeature>()
    private var fullScreenMediaSessionFeature =
        ViewBoundFeatureWrapper<MediaSessionFullscreenFeature>()
    private val searchFeature = ViewBoundFeatureWrapper<SearchFeature>()
    private var pipFeature: PictureInPictureFeature? = null
    val readerViewFeature = ViewBoundFeatureWrapper<ReaderModeIntegration>()

    /**
     * Handles back-press when the current tab has no history left: removes
     * external / custom-tab sessions, or falls back to the parent tab if the
     * current tab was opened from another. Replaces the previous hand-rolled
     * `removeSessionIfNeeded()` copy of the same logic.
     */
    private val lastTabFeature = ViewBoundFeatureWrapper<LastTabFeature>()

    var customTabSessionId: String? = null

    @VisibleForTesting
    internal var browserInitialized: Boolean = false
    private var initUIJob: Job? = null
    protected var webAppToolbarShouldBeVisible = true

    private val sharedViewModel: SharedViewModel by activityViewModels()

    private var _binding: FragmentBrowserBinding? = null
    protected val binding get() = _binding!!
    protected val bindingOrNull: FragmentBrowserBinding? get() = _binding

    @CallSuper
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        // Only pin SessionFeature for a real custom tab. A normal tab id in this arg
        // freezes EngineView on that session after later selectTab() calls.
        val argSessionId = requireArguments().getString(EXTRA_SESSION_ID)
        customTabSessionId = argSessionId?.takeIf {
            requireContext().components.store.state.findCustomTab(it) != null
        }

        _binding = FragmentBrowserBinding.inflate(inflater, container, false)
        val view = binding.root
        
        // Note: activeSessionId is provided during navigation but we DON'T need to select it again here
        // because it's already selected in the calling fragment (ComposeHomeFragment) before navigation
        // getCurrentTab() will return the already-selected tab which is what we want

        val activity = activity as BrowserActivity
        val originalContext = ActivityContextWrapper.getOriginalContext(activity)
        binding.engineView.setActivityContext(originalContext)

        return view
    }

    final override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        initializeUI(view)

        if (customTabSessionId == null) {
            // We currently only need this observer to navigate to home
            // in case all tabs have been removed on startup. No need to
            // this if we have a known session to display.
            observeRestoreComplete(requireContext().components.store, findNavController())
        }

        observeTabSelection(requireContext().components.store)
    }

    private fun initializeUI(view: View) {
        val tab = getCurrentTab()
        browserInitialized = if (tab != null) {
            initializeUI(view, tab)
            true
        } else {
            false
        }
    }

    @CallSuper
    internal open fun initializeUI(view: View, tab: SessionState) {
        val context = requireContext()
        val store = context.components.store
        val activity = requireActivity() as BrowserActivity

        // Setup edge-to-edge for fragment - don't apply padding to browserLayout
        setupEdgeToEdgeForFragment()

        val toolbarHeight = resources.getDimensionPixelSize(R.dimen.browser_toolbar_height)

        browserAnimator = BrowserAnimator(
            fragment = WeakReference(this),
            engineView = WeakReference(binding.engineView),
            swipeRefresh = WeakReference(binding.swipeRefresh),
            viewLifecycleScope = WeakReference(viewLifecycleOwner.lifecycleScope)
        ).apply {
            beginAnimateInIfNecessary()
        }

        val openInFenixIntent = Intent(context, IntentReceiverActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(BrowserActivity.OPEN_TO_BROWSER, true)
        }

        val browserToolbarController = DefaultBrowserToolbarController(
            store = store,
            activity = activity,
            navController = findNavController(),
            engineView = binding.engineView,
            customTabSessionId = customTabSessionId,
            onTabCounterClicked = {
                thumbnailsFeature.get()?.requestScreenshot("tab_counter_click")

                // Show the new bottom sheet tabs dialog
                val tabsBottomSheet =
                    com.prirai.android.nira.browser.tabs.TabsBottomSheetFragment.newInstance()
                tabsBottomSheet.show(
                    parentFragmentManager,
                    com.prirai.android.nira.browser.tabs.TabsBottomSheetFragment.TAG
                )
            }
        )
        val browserToolbarMenuController = DefaultBrowserToolbarMenuController(
            activity = activity,
            navController = findNavController(),
            findInPageLauncher = { 
                findInPageIntegration.get()?.launch()
            },
            browserAnimator = browserAnimator,
            customTabSessionId = customTabSessionId,
            store = store,
        )

        _browserInteractor = BrowserInteractor(
            browserToolbarController,
            browserToolbarMenuController
        )

        // Initialize UnifiedToolbar for subclasses
        initializeUnifiedToolbar(view, tab)

        // Set up custom Find in Page component
        setupFindInPage(view)

        contextMenuIntegration.set(
            feature = ContextMenuIntegration(
                context = requireContext(),
                fragmentManager = parentFragmentManager,
                browserStore = components.store,
                tabsUseCases = components.tabsUseCases,
                contextMenuUseCases = components.contextMenuUseCases,
                parentView = view,
                sessionId = customTabSessionId
            ),
            owner = this,
            view = view
        )

        // Setup reader view and reload/stop button features using unifiedToolbar's browser toolbar
        unifiedToolbar?.getBrowserToolbar()?.let { toolbar ->
            readerViewFeature.set(
                feature = ReaderModeIntegration(
                    requireContext(),
                    components.engine,
                    components.store,
                    toolbar,
                    binding.readerViewBar,
                    binding.readerViewAppearanceButton,
                    parentFragmentManager
                ),
                owner = this,
                view = view
            )

            // Reload/Stop is owned by UnifiedToolbar (see UnifiedToolbar.kt:470),
            // so no ReloadStopButtonIntegration wrapper is bound at this level -
            // binding one here would duplicate the reload button.
        }

        promptsFeature.set(
            PromptFeature(
                fragment = this,
                store = components.store,
                tabsUseCases = components.tabsUseCases,
                fragmentManager = parentFragmentManager,
                fileUploadsDirCleaner = components.fileUploadsDirCleaner,
                loginValidationDelegate = components.loginValidationDelegate,
                isLoginAutofillEnabled = { UserPreferences(requireContext()).usesFirefoxPasswords() },
                isSaveLoginEnabled = { UserPreferences(requireContext()).usesFirefoxPasswords() },
                loginExceptionStorage = com.prirai.android.nira.browser.passwords.SharedPrefsLoginExceptions(requireContext()),
                loginDelegate = object : mozilla.components.feature.prompts.login.LoginDelegate {
                    override val loginPickerView get() = binding.loginSelectBar
                    override val onManageLogins = {
                        startActivity(
                            android.content.Intent(
                                requireContext(),
                                com.prirai.android.nira.browser.passwords.CredentialsActivity::class.java,
                            ),
                        )
                    }
                },
                creditCardValidationDelegate = components.creditCardValidationDelegate,
                isCreditCardAutofillEnabled = { UserPreferences(requireContext()).usesFirefoxPasswords() },
                isAddressAutofillEnabled = { UserPreferences(requireContext()).usesFirefoxPasswords() },
                creditCardDelegate = object : mozilla.components.feature.prompts.creditcard.CreditCardDelegate {
                    override val creditCardPickerView get() = binding.creditCardSelectBar
                    override val onManageCreditCards = {
                        startActivity(
                            android.content.Intent(
                                requireContext(),
                                com.prirai.android.nira.browser.passwords.CredentialsActivity::class.java,
                            ).putExtra("tab", 1),
                        )
                    }
                },
                addressDelegate = object : mozilla.components.feature.prompts.address.AddressDelegate {
                    override val addressPickerView get() = binding.addressSelectBar
                    override val onManageAddresses = {
                        startActivity(
                            android.content.Intent(
                                requireContext(),
                                com.prirai.android.nira.browser.passwords.CredentialsActivity::class.java,
                            ).putExtra("tab", 2),
                        )
                    }
                },
                onNeedToRequestPermissions = { permissions ->
                    requestInPlacePermissions(REQUEST_KEY_PROMPT_PERMISSIONS, permissions) { result ->
                        promptsFeature.get()?.onPermissionsResult(
                            result.keys.toTypedArray(),
                            result.values.map {
                                when (it) {
                                    true -> PackageManager.PERMISSION_GRANTED
                                    false -> PackageManager.PERMISSION_DENIED
                                }
                            }.toIntArray(),
                        )
                    }
                },
            ),
            this,
            view,
        )

        fullScreenMediaSessionFeature.set(
            feature = MediaSessionFullscreenFeature(
                requireActivity(),
                context.components.store,
                customTabSessionId
            ),
            owner = this,
            view = view
        )

        pipFeature = PictureInPictureFeature(
            store = store,
            activity = requireActivity(),
            tabId = customTabSessionId
        )

        appLinksFeature.set(
            feature = AppLinksFeature(
                context,
                store = store,
                sessionId = customTabSessionId,
                fragmentManager = parentFragmentManager,
                launchInApp = {
                    UserPreferences(context).shouldLaunchInApp(isCustomTab = customTabSessionId != null)
                },
                shouldPrompt = { UserPreferences(context).shouldPromptOpenInApp() },
                alwaysOpenCheckboxAction = {
                    UserPreferences(context).openLinksInApps = UserPreferences.OPEN_LINKS_ALWAYS
                },
                loadUrlUseCase = context.components.sessionUseCases.loadUrl
            ),
            owner = this,
            view = view
        )

        sessionFeature.set(
            feature = SessionFeature(
                requireContext().components.store,
                requireContext().components.sessionUseCases.goBack,
                requireContext().components.sessionUseCases.goForward,
                binding.engineView,
                customTabSessionId
            ),
            owner = this,
            view = view
        )

        // Upstream LastTabFeature handles back-press when the current tab has
        // no more history: it removes external/custom-tab sessions (finishing
        // the host activity) and reselects the parent tab for context-menu-
        // opened tabs. Replaces the hand-rolled logic that used to live in
        // BaseBrowserFragment.removeSessionIfNeeded().
        lastTabFeature.set(
            feature = LastTabFeature(
                store = requireContext().components.store,
                tabId = customTabSessionId,
                removeTabUseCase = requireContext().components.tabsUseCases.removeTab,
                activity = requireActivity(),
            ),
            owner = this,
            view = view,
        )

        searchFeature.set(
            feature = SearchFeature(store, customTabSessionId) { request, tabId ->
                val parentSession = store.state.findTabOrCustomTab(tabId)
                val useCase = if (request.isPrivate) {
                    requireContext().components.searchUseCases.newPrivateTabSearch
                } else {
                    requireContext().components.searchUseCases.newTabSearch
                }

                if (parentSession is CustomTabSessionState) {
                    useCase.invoke(request.query)
                    requireActivity().startActivity(openInFenixIntent)
                } else {
                    useCase.invoke(request.query, parentSessionId = parentSession?.id)
                }
            },
            owner = this,
            view = view
        )

        // Site-permission prompts (geolocation, notifications, camera, mic,
        // DRM, autoplay, persistent storage, cross-origin storage access,
        // MIDI). AC's SitePermissionsDialogFragment reads these styling
        // fields on its first layout and respects them for the dialog's
        // window placement.
        //
        // - gravity = CENTER: anchor the dialog in the middle of the window
        //   instead of at the toolbar edge. The old BOTTOM gravity made the
        //   prompt appear overlapping the toolbar when the toolbar was at
        //   the bottom (default), which felt cramped and inconsistent with
        //   Material 3 dialog guidelines (Material 3 dialogs are modal
        //   centered surfaces).
        // - shouldWidthMatchParent = true: tell AC's SitePermissionsDialogFragment
        //   to call `setLayout(MATCH_PARENT, WRAP_CONTENT)` + make the dialog
        //   window background transparent. Without this flag, AC leaves the
        //   window at the system default WRAP_CONTENT in both dimensions,
        //   which clamps the dialog to its measured minimum (icon + title
        //   next to a two-column button stack) - cramped and unreadable.
        //   The horizontal insets that make the dialog look like a floating
        //   card instead of a full-bleed sheet come from the overridden
        //   `res/layout/mozac_site_permissions_prompt.xml` which gives the
        //   root a card background + 24dp side margins.
        //
        // Button colors stay accented (secondary_icon / white) so
        // Allow is still visually distinct from Deny, which uses the M3
        // outlined-button style defined on the overridden layout.
        val accentHighContrastColor = R.color.secondary_icon

        sitePermissionsFeature.set(
            feature = SitePermissionsFeature(
                context = context,
                storage = context.components.permissionStorage,
                fragmentManager = parentFragmentManager,
                promptsStyling = SitePermissionsFeature.PromptsStyling(
                    gravity = android.view.Gravity.CENTER,
                    shouldWidthMatchParent = true,
                ),
                // Pre-check "Remember decision for this site" so Allow/Deny
                // persists by default. AC's default is false (unchecked),
                // which means a user who tapped Deny without first ticking
                // the box ends up with a *temporary* decision - the prompt
                // reappears on reload. The user's expected contract is
                // "my choice sticks unless I say otherwise", so we flip
                // the default. Matches Fenix's choice via `DialogConfig`.
                dialogConfig = SitePermissionsFeature.DialogConfig(
                    shouldPreselectDoNotAskAgain = true,
                ),
                sessionId = customTabSessionId,
                onNeedToRequestPermissions = { permissions ->
                    requestPermissions(permissions, REQUEST_CODE_APP_PERMISSIONS)
                },
                onShouldShowRequestPermissionRationale = {
                    shouldShowRequestPermissionRationale(
                        it
                    )
                },
                store = store,
                coroutineScope = viewLifecycleOwner.lifecycleScope
            ),
            owner = this,
            view = view
        )

        downloadsFeature.set(
            feature = DownloadsFeature(
                requireContext().applicationContext,
                store = components.store,
                useCases = components.downloadsUseCases,
                // Issue #71: fragmentManager was null which silently disabled
                // the third-party download-app chooser. Upstream's
                // DownloadsFeature.showAppDownloaderDialog / showDownloadDialog
                // both early-return unless a non-null, non-destroyed
                // FragmentManager is available. `childFragmentManager` is
                // what Fenix and the custom-tab flow use for the same
                // purpose - matches ExternalAppBrowserFragment.kt.
                fragmentManager = childFragmentManager,
                shouldForwardToThirdParties = { UserPreferences(requireContext()).promptExternalDownloader },
                customFirstPartyDownloadDialog = { state, duplicate, positive, negative, openFile ->
                    com.prirai.android.nira.downloads.NiraDownloadPrompt.show(activity, state, duplicate, positive, negative, openFile)
                },
                onDownloadStopped = { download, id, status ->
                    debug("Download ID#$id $download with status $status is done.")
                },
                downloadFileUtils = mozilla.components.support.utils.DefaultDownloadFileUtils(
                    context = requireContext().applicationContext,
                    downloadLocation = {
                        android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_DOWNLOADS
                        ).path
                    }
                ),
                downloadManager = FetchDownloadManager(
                    requireContext().applicationContext,
                    components.store,
                    DownloadService::class,
                    notificationsDelegate = components.notificationsDelegate
                ),
                tabId = customTabSessionId,
                onNeedToRequestPermissions = { permissions ->
                    requestPermissions(permissions, REQUEST_CODE_DOWNLOAD_PERMISSIONS)
                }),
            owner = this,
            view = view,
        )

        fullScreenFeature.set(
            feature = FullScreenFeature(
                requireContext().components.store,
                requireContext().components.sessionUseCases,
                customTabSessionId,
                ::viewportFitChange,
                ::fullScreenChanged
            ),
            owner = this,
            view = view
        )

        expandToolbarOnNavigation(store)

        // Setup swipe to refresh
        binding.swipeRefresh.isEnabled = shouldPullToRefreshBeEnabled()

        if (binding.swipeRefresh.isEnabled) {
            val primaryTextColor = ContextCompat.getColor(requireContext(), R.color.primary_icon)
            binding.swipeRefresh.setColorSchemeColors(primaryTextColor)
            
            // Set the refresh icon to start from below the status bar
            val statusBarHeight = resources.getDimensionPixelSize(
                resources.getIdentifier("status_bar_height", "dimen", "android")
            )
            binding.swipeRefresh.setProgressViewOffset(
                false,
                statusBarHeight,
                statusBarHeight + resources.getDimensionPixelSize(R.dimen.browser_toolbar_height)
            )
            
            swipeRefreshFeature.set(
                feature = SwipeRefreshFeature(
                    requireContext().components.store,
                    requireContext().components.sessionUseCases.reload,
                    binding.swipeRefresh,
                    ({}),
                    customTabSessionId
                ),
                owner = this,
                view = view
            )
            
            // Observe tab changes to re-enable swipe refresh when switching tabs
            consumeFlow(store) { flow ->
                flow.map { state -> state.selectedTabId }
                    .distinctUntilChanged()
                    .collect {
                        // Re-evaluate if swipe refresh should be enabled for this tab
                        binding.swipeRefresh.isEnabled = shouldPullToRefreshBeEnabled()
                    }
            }
        }

        webExtensionPromptFeature.set(
            feature = WebExtensionPromptFeature(
                store = components.store,
                provideAddons = ::provideAddons,
                context = requireContext(),
                fragmentManager = parentFragmentManager,
                onLinkClicked = { url, _ ->
                    components.tabsUseCases.addTab.invoke(url, selectTab = true)
                },
                view = view,
            ),
            owner = this,
            view = view,
        )

        Log.d("FxaAuth", "registering FxaWebChannelFeature (customTabSessionId=$customTabSessionId)")
        fxaWebChannelFeature.set(
            feature = FxaWebChannelFeature(
                customTabSessionId = customTabSessionId,
                runtime = components.engine,
                store = components.store,
                accountManager = components.fxaSyncManager.accountManager,
                serverConfig = components.fxaSyncManager.serverConfig,
                fxaCapabilities = setOf(FxaCapability.ChooseWhatToSync),
            ),
            owner = this,
            view = view,
        )

        initializeEngineView(toolbarHeight)
        
        // Defer heavy feature initialization to visual completeness queue
        context.components.visualCompletenessQueue.runIfReadyOrQueue {
            // Future: Additional feature initialization can go here
        }
    }
    
    private fun setupFindInPage(view: View) {
        val stub = view.findViewById<ViewStub>(R.id.stubFindInPage) ?: return
        
        findInPageIntegration.set(
            feature = FindInPageIntegration(
                store = requireContext().components.store,
                sessionId = customTabSessionId,
                stub = stub,
                engineView = binding.engineView,
                toolbarInfo = unifiedToolbar?.getBrowserToolbar()?.let { toolbar ->
                    FindInPageIntegration.ToolbarInfo(
                        toolbar = toolbar,
                        isToolbarDynamic = true,
                        isToolbarPlacedAtTop = true
                    )
                } ?: return,
                prepareLayout = {
                    // Layout adjustments when find in page opens
                },
                restorePreviousLayout = {
                    // Layout restoration when find in page closes
                }
            ),
            owner = this,
            view = view
        )
    }

    private suspend fun provideAddons(): List<Addon> {
        return withContext(IO) {
            val addons = requireContext().components.addonManager.getAddons(allowCache = false)
            addons
        }
    }

    @VisibleForTesting
    internal fun expandToolbarOnNavigation(store: BrowserStore) {
        consumeFlow(store) { flow ->
            flow.mapNotNull { state ->
                state.findTabOrCustomTabOrSelectedTab(customTabSessionId)
            }
                .ifAnyChanged { tab ->
                    arrayOf(tab.content.url, tab.content.loadRequest)
                }
                .collect {
                    findInPageIntegration.onBackPressed()
                    unifiedToolbar?.expand()
                }
        }
    }

    /**
     * The tab associated with this fragment.
     */
    val tab: SessionState
        get() = customTabSessionId?.let { components.store.state.findTabOrCustomTab(it) }
        // Workaround for tab not existing temporarily.
            ?: createTab("about:blank")

    /**
     * Re-initializes [DynamicDownloadDialog] if the user hasn't dismissed the dialog
     * before navigating away from it's original tab.
     * onTryAgain it will use [ContentAction.UpdateDownloadAction] to re-enqueue the former failed
     * download, because [DownloadsFeature] clears any queued downloads onStop.
     * */
    @VisibleForTesting
    internal fun resumeDownloadDialogState(
        sessionId: String?
    ) {
        val savedDownloadState =
            sharedViewModel.downloadDialogState[sessionId]

        if (savedDownloadState == null || sessionId == null) {
            return
        }

        unifiedToolbar?.expand()
    }


    
    @VisibleForTesting
    internal fun shouldPullToRefreshBeEnabled(): Boolean {
        return UserPreferences(requireContext()).swipeToRefresh
    }



    @VisibleForTesting
    internal fun initializeEngineView(toolbarHeight: Int) {
        // Return if fragment is detached or binding is null
        if (context == null) return
        if (_binding == null) return

        val context = requireContext()
        val prefs = UserPreferences(context)

        // Enable dynamic toolbar with toolbar height for content coordination
        binding.engineView.setDynamicToolbarMaxHeight(toolbarHeight)
        
        // Get actual toolbar height (may differ from parameter if components are hidden)
        // Use post to ensure toolbar is measured
        unifiedToolbar?.post {
            // Guard: view may have been destroyed while this was queued
            if (_binding == null) return@post

            val actualToolbarHeight = unifiedToolbar?.height ?: toolbarHeight

            // Reserve layout space for the pinned toolbar. BOTTOM-mode uses
            // bottomMargin on swipeRefresh (which shortens the engine view's
            // layout bounds so page content never draws under the toolbar);
            // TOP-mode uses top padding (so SwipeRefreshLayout's own
            // overscroll indicator still draws from the real top edge).
            //
            // UnifiedToolbar.reconcileEngineViewHeight() updates these
            // values whenever the toolbar's visible height changes
            // (minimal state toggle, rotation, font-scale), so this
            // initial setup only has to seed the first-frame values.
            val swipeRefreshParams = binding.swipeRefresh.layoutParams as CoordinatorLayout.LayoutParams

            when (prefs.toolbarPosition) {
                com.prirai.android.nira.components.toolbar.ToolbarPosition.BOTTOM.ordinal -> {
                    binding.swipeRefresh.setPadding(0, 0, 0, 0)
                    swipeRefreshParams.bottomMargin = actualToolbarHeight
                    swipeRefreshParams.topMargin = 0
                }
                else -> {
                    binding.swipeRefresh.setPadding(0, actualToolbarHeight, 0, 0)
                    swipeRefreshParams.topMargin = 0
                    swipeRefreshParams.bottomMargin = 0
                }
            }

            binding.swipeRefresh.clipToPadding = false // Allow overscroll effects
            binding.swipeRefresh.layoutParams = swipeRefreshParams
            binding.swipeRefresh.requestLayout()
        }
    }

    @VisibleForTesting
    internal fun observeRestoreComplete(store: BrowserStore, navController: NavController) {
        val activity = activity as BrowserActivity
        consumeFlow(store) { flow ->
            flow.map { state -> state.restoreComplete }
                .distinctUntilChanged()
                .collect { restored ->
                    if (restored) {
                        // Synchronize LRU manager with restored tabs
                        val lruManager = com.prirai.android.nira.browser.tabs.TabLRUManager.getInstance(requireContext())
                        val currentTabIds = store.state.tabs.map { it.id }
                        lruManager.synchronizeWithTabs(currentTabIds)

                        // Read the CURRENT store state, not the emitted
                        // snapshot: the tab-count observer below can receive
                        // the very same empty-state emission and both must
                        // not create a tab from it. Checking the live state
                        // makes the creation idempotent - whichever collector
                        // runs first dispatches addTab synchronously, and
                        // the other sees the new tab and skips.
                        val current = store.state
                        val tabs =
                            current.getNormalOrPrivateTabs(
                                activity.browsingModeManager.mode.isPrivate
                            )
                        if (tabs.isEmpty() || current.selectedTabId == null) {
                            // BrowserFragment renders the homepage inline, so stay here
                            // (the legacy home fragment lacks the unified toolbar features).
                            createHomepagePreferenceTab()
                        }
                    }
                }
        }
    }

    /**
     * The single "make sure a tab exists" path both startup observers share:
     * navigates to the home fragment and creates one tab per the user's
     * homepage preference. Callers must re-check the CURRENT store state
     * right before calling - the AC RestoreAction reducer ADDS restored
     * tabs to whatever already exists, so a tab created before the session
     * restore lands survives forever.
     */
    private fun createHomepagePreferenceTab() {
        when (UserPreferences(requireContext()).homepageType) {
            HomepageChoice.VIEW.ordinal -> {
                // Load about:homepage in BrowserFragment (HTML homepage)
                components.tabsUseCases.addTab.invoke(
                    "about:homepage",
                    selectTab = true
                )
            }

            HomepageChoice.BLANK_PAGE.ordinal -> {
                components.tabsUseCases.addTab.invoke(
                    "about:blank",
                    selectTab = true
                )
            }

            HomepageChoice.ONLY_SEARCH_BAR.ordinal -> {
                components.tabsUseCases.addTab.invoke(
                    "about:homepage",
                    selectTab = true
                )
            }
        }
    }

    @VisibleForTesting
    internal fun observeTabSelection(store: BrowserStore) {
        consumeFlow(store) { flow ->
            flow.distinctUntilChangedBy {
                it.selectedTabId
            }
                .mapNotNull {
                    it.selectedTab
                }
                .collect {
                    handleTabSelected(it)
                }
        }
        
        // Also observe when all tabs are closed. Gated on restoreComplete:
        // before the session restore lands the store is legitimately empty,
        // and creating a tab then permanently pollutes the session (the AC
        // RestoreAction reducer ADDS restored tabs to whatever already
        // exists - it never replaces). This was the "two new tabs on every
        // start" bug: this collector and observeRestoreComplete could each
        // receive the same empty-state emission and both create a tab.
        // Reading the CURRENT state (not the emitted snapshot) at handling
        // time makes the two observers idempotent against each other.
        val activity = activity as? BrowserActivity
        consumeFlow(store) { flow ->
            flow.map { state ->
                state.restoreComplete to state.getNormalOrPrivateTabs(
                    activity?.browsingModeManager?.mode?.isPrivate ?: false
                ).size
            }
                .distinctUntilChanged()
                .collect { (restored, _) ->
                    if (!restored || !isAdded || view == null) return@collect
                    if (store.state.getNormalOrPrivateTabs(
                            activity?.browsingModeManager?.mode?.isPrivate ?: false
                        ).isNotEmpty()
                    ) return@collect

                    // All tabs closed: create a new tab; the homepage renders inline here
                    createHomepagePreferenceTab()
                }
        }
    }

    private fun handleTabSelected(selectedTab: TabSessionState) {
        if (!this.isRemoving) {
            updateThemeForSession(selectedTab)
        }

        if (browserInitialized) {
            view?.let { view ->
                fullScreenChanged(false)
                // Expand unified toolbar instead of legacy toolbar
                unifiedToolbar?.expand()
                resumeDownloadDialogState(selectedTab.id)
            }
        } else {
            view?.let { view -> initializeUI(view) }
        }
    }

    @CallSuper
    override fun onResume() {
        super.onResume()
        val components = requireContext().components

        val preferredColorScheme = components.darkEnabled()
        if (components.engine.settings.preferredColorScheme != preferredColorScheme) {
            components.engine.settings.preferredColorScheme = preferredColorScheme
            components.sessionUseCases.reload()
        }
        (requireActivity() as AppCompatActivity).supportActionBar?.hide()

        components.store.state.findTabOrCustomTabOrSelectedTab(customTabSessionId)?.let {
            updateThemeForSession(it)
        }
    }

    @CallSuper
    override fun onPause() {
        super.onPause()
        if (findNavController().currentDestination?.id != R.id.searchDialogFragment) {
            view?.hideKeyboard()
        }
    }

    @CallSuper
    override fun onStop() {
        super.onStop()
        initUIJob?.cancel()

        requireContext().components.store.state.findTabOrCustomTabOrSelectedTab(customTabSessionId)
            ?.let { session ->
                // If we didn't enter PiP, exit full screen on stop
                if (!session.content.pictureInPictureEnabled && fullScreenFeature.onBackPressed()) {
                    fullScreenChanged(false)
                }
            }
    }

    @CallSuper
    override fun onBackPressed(): Boolean {
        // Check features in order of priority
        if (readerViewFeature.onBackPressed()) return true
        if (findInPageIntegration.onBackPressed()) return true
        if (fullScreenFeature.onBackPressed()) return true
        if (promptsFeature.onBackPressed()) return true
        if (sessionFeature.onBackPressed()) return true

        // As fallback, walk page history if possible.
        val currentTab = requireContext().components.store.state.findTabOrCustomTabOrSelectedTab(customTabSessionId)
        if (currentTab?.content?.canGoBack == true) {
            requireContext().components.sessionUseCases.goBack.invoke(currentTab.id)
            return true
        }

        // No page history left: hand off to LastTabFeature, which mirrors the
        // upstream contract - external / custom-tab sessions get finished,
        // parent-tab-opened tabs reselect their parent, and anything else
        // returns false so the host can navigate back to Home.
        return lastTabFeature.onBackPressed()
    }

    /**
     * Saves the external app session ID to be restored later in [onViewStateRestored].
     */
    final override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_CUSTOM_TAB_SESSION_ID, customTabSessionId)
    }

    /**
     * Retrieves the external app session ID saved by [onSaveInstanceState].
     */
    final override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        savedInstanceState?.getString(KEY_CUSTOM_TAB_SESSION_ID)?.let {
            if (requireContext().components.store.state.findCustomTab(it) != null) {
                customTabSessionId = it
            }
        }
    }

    /**
     * Forwards permission grant results to one of the features.
     */
    private var qrScanner: com.prirai.android.nira.integration.QrScannerIntegration? = null

    /** Scans a QR code and opens the result in the current tab (or a new one if none). */
    protected fun scanQrCode() {
        val scanner = com.prirai.android.nira.integration.QrScannerIntegration(
            context = requireContext(),
            fragment = this,
            onScanResult = { scanned ->
                val store = requireContext().components.store
                (activity as? BrowserActivity)?.openToBrowserAndLoad(
                    searchTermOrURL = scanned.trim(),
                    newTab = store.state.selectedTabId == null,
                    from = BrowserDirection.FromGlobal,
                    engine = store.state.search.selectedOrDefaultSearchEngine,
                )
            },
            onNeedToRequestPermissions = { requestPermissions(it, REQUEST_CODE_QR_PERMISSIONS) },
        )
        qrScanner = scanner
        scanner.scan()
    }

    final override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        val feature: PermissionsFeature? = when (requestCode) {
            REQUEST_CODE_DOWNLOAD_PERMISSIONS -> downloadsFeature.get()
            REQUEST_CODE_PROMPT_PERMISSIONS -> promptsFeature.get()
            REQUEST_CODE_APP_PERMISSIONS -> sitePermissionsFeature.get()
            REQUEST_CODE_QR_PERMISSIONS -> {
                qrScanner?.onPermissionsResult(permissions, grantResults)
                null
            }
            else -> null
        }
        feature?.onPermissionsResult(permissions, grantResults)
    }

    /**
     * Forwards activity results to the [ActivityResultHandler] features.
     */
    override fun onActivityResult(requestCode: Int, data: Intent?, resultCode: Int): Boolean {
        return listOf(
            promptsFeature
        ).any { it.onActivityResult(requestCode, data, resultCode) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        promptsFeature.withFeature { it.onActivityResult(requestCode, data, resultCode) }
    }

    // `removeSessionIfNeeded` was a hand-rolled copy of upstream's
    // `LastTabFeature.onBackPressed` (mozilla.components.feature.tabs).
    // It has been replaced by the `lastTabFeature` ViewBoundFeatureWrapper -
    // see `onBackPressed()` above.

    /**
     * Set the activity normal/private theme to match the current session.
     */
    @VisibleForTesting
    internal fun updateThemeForSession(session: SessionState) {
        val sessionMode = BrowsingMode.fromBoolean(session.content.private)
        (activity as BrowserActivity).browsingModeManager.mode = sessionMode
    }

    @VisibleForTesting
    internal fun getCurrentTab(): SessionState? {
        return requireContext().components.store.state.findTabOrCustomTabOrSelectedTab(customTabSessionId)
    }

    override fun onHomePressed() = pipFeature?.onHomePressed() ?: false

    /**
     * Exit fullscreen mode when exiting PIP mode
     */
    private fun pipModeChanged(session: SessionState) {
        if (!session.content.pictureInPictureEnabled && session.content.fullScreen) {
            onBackPressed()
            fullScreenChanged(false)
        }
    }

    final override fun onPictureInPictureModeChanged(enabled: Boolean) {
        pipFeature?.onPictureInPictureModeChanged(enabled)
    }

    private fun viewportFitChange(layoutInDisplayCutoutMode: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val layoutParams = activity?.window?.attributes
            layoutParams?.layoutInDisplayCutoutMode = layoutInDisplayCutoutMode
            activity?.window?.attributes = layoutParams
        }
    }

    @VisibleForTesting
    internal open fun fullScreenChanged(inFullScreen: Boolean) {
        if (inFullScreen) {
            // Close find in page bar if opened
            findInPageIntegration.onBackPressed()

            requireActivity().enterImmersiveMode(
                setOnApplyWindowInsetsListener = { key: String, listener: OnApplyWindowInsetsListener ->
                    binding.engineView.addWindowInsetsListener(key, listener)
                },
            )
            (view as? SwipeGestureLayout)?.isSwipeEnabled = false

            // Completely hide and collapse toolbar
            unifiedToolbar?.collapse()
            unifiedToolbar?.visibility = View.GONE
            
            // Reset engine view layout - remove all margins and behaviors
            val browserEngine = binding.swipeRefresh.layoutParams as CoordinatorLayout.LayoutParams
            browserEngine.bottomMargin = 0
            browserEngine.topMargin = 0
            browserEngine.behavior = null
            binding.swipeRefresh.translationY = 0f
            binding.swipeRefresh.layoutParams = browserEngine
            
            // Remove padding from swipeRefresh for true fullscreen
            binding.swipeRefresh.setPadding(0, 0, 0, 0)

            // Disable dynamic toolbar
            binding.engineView.setDynamicToolbarMaxHeight(0)
            
            // Notify subclasses about fullscreen change (for modern toolbar system)
            onFullScreenModeChanged(true)
        } else {
            requireActivity().exitImmersiveMode(
                unregisterOnApplyWindowInsetsListener = binding.engineView::removeWindowInsetsListener,
            )
            (view as? SwipeGestureLayout)?.isSwipeEnabled = true

            if (webAppToolbarShouldBeVisible) {
                unifiedToolbar?.visibility = View.VISIBLE
                val toolbarHeight = resources.getDimensionPixelSize(R.dimen.browser_toolbar_height)
                initializeEngineView(toolbarHeight)
                unifiedToolbar?.expand()
            }
            
            // Restore window insets padding to swipeRefresh
            binding.swipeRefresh.requestApplyInsets()
            
            // Notify subclasses about fullscreen change (for modern toolbar system)
            onFullScreenModeChanged(false)
        }

        // Keep swipe refresh disabled - we use custom gesture for fullscreen
        binding.swipeRefresh.isEnabled = false
    }
    
    /**
     * Hook for subclasses to handle fullscreen mode changes
     * (e.g., BrowserFragment can hide/show modern toolbar system)
     */
    protected open fun onFullScreenModeChanged(inFullScreen: Boolean) {
        // Default: do nothing, subclasses can override
    }
    
    /**
     * Setup edge-to-edge for the fragment.
     * Ensures proper inset handling for web content including:
     * - System bars (status bar, navigation bar)
     * - Toolbars (address bar, tab bar, contextual bar)
     * - Keyboard (IME)
     */
    private fun setupEdgeToEdgeForFragment() {
        // Initialize web content position manager for comprehensive handling
        // Uses callback functions to get toolbar heights dynamically
        // The custom-tab fragment positions its own content (its header
        // replaces the toolbar, so the main browser's toolbar-relative
        // padding would double the status bar). ExternalAppBrowserFragment
        // pads browserLayout for both the header and the opposite system
        // bar in setupCustomTabContentPadding.
        if (customTabSessionId == null) {
            webContentPositionManager = com.prirai.android.nira.browser.WebContentPositionManager(
                engineView = binding.engineView,
                swipeRefreshView = binding.swipeRefresh,
                rootView = binding.root,
                getTopToolbarHeight = { getTopToolbarHeight() },
                getBottomToolbarHeight = { getBottomToolbarHeight() }
            )
            webContentPositionManager?.initialize()
        }
        
        // Keyboard: same approach as Fenix. AC's ImeInsetsSynchronizer waits for the IME animation
        // to finish before shrinking the fragment, so the web content is resized once (not per frame).
        mozilla.components.support.ktx.android.view.ImeInsetsSynchronizer.setup(
            targetView = binding.root,
            insetsSource = binding.browserLayout,
            synchronizeViewWithIME = false,
            onIMEAnimationStarted = { showing, _ ->
                if (!showing) setKeyboardMargin(0)
            },
            onIMEAnimationFinished = { showing, height ->
                if (showing || height == 0) setKeyboardMargin(height)
            },
        )
    }

    private fun setKeyboardMargin(bottom: Int) {
        val root = _binding?.root ?: return
        val params = root.layoutParams as? android.view.ViewGroup.MarginLayoutParams ?: return
        if (params.bottomMargin != bottom) {
            params.bottomMargin = bottom
            root.requestLayout()
        }
    }
    
    /**
     * Get the current VISIBLE height of top toolbars (accounting for scroll/collapse)
     */
    private fun getTopToolbarHeight(): Int {
        val prefs = UserPreferences(requireContext())
        return if (prefs.toolbarPosition == ToolbarPosition.TOP.ordinal) {
            val toolbarView = unifiedToolbar?.getToolbarView()
            if (toolbarView != null && toolbarView.height > 0) {
                // Account for translationY - when toolbar scrolls up, translationY is negative
                val visibleHeight = toolbarView.height + toolbarView.translationY.toInt()
                // Ensure we don't return negative values
                maxOf(0, visibleHeight)
            } else {
                resources.getDimensionPixelSize(R.dimen.browser_toolbar_height)
            }
        } else {
            0
        }
    }
    
    /**
     * Get the current height of bottom toolbars
     */
    private fun getBottomToolbarHeight(): Int {
        val prefs = UserPreferences(requireContext())
        val isTopToolbar = prefs.toolbarPosition != ToolbarPosition.BOTTOM.ordinal
        
        return if (isTopToolbar) {
            // In TOP mode: only bottom components (tab bar + contextual toolbar) are at bottom
            var height = 0
            unifiedToolbar?.getTabGroupBar()?.takeIf { it.isVisible }?.let {
                height += it.height
            }
            unifiedToolbar?.getContextualToolbar()?.takeIf { it.isVisible }?.let {
                height += it.height
            }
            
            // If not measured yet, estimate
            if (height == 0) {
                resources.getDimensionPixelSize(R.dimen.contextual_toolbar_height)
            } else {
                height
            }
        } else {
            // In BOTTOM mode: address bar + tab bar + contextual toolbar all at bottom
            var height = 0
            unifiedToolbar?.getToolbarView()?.let { height += it.height }
            unifiedToolbar?.getTabGroupBar()?.takeIf { it.isVisible }?.let {
                height += it.height
            }
            unifiedToolbar?.getContextualToolbar()?.takeIf { it.isVisible }?.let {
                height += it.height
            }
            
            // If not measured yet, estimate
            if (height == 0) {
                resources.getDimensionPixelSize(R.dimen.browser_toolbar_height) +
                resources.getDimensionPixelSize(R.dimen.contextual_toolbar_height)
            } else {
                height
            }
        }
    }
    
    /**
     * Request web content position update - should be called when toolbar visibility/size changes
     */
    protected fun requestWebContentPositionUpdate() {
        webContentPositionManager?.requestUpdate()
    }

    /*
     * Dereference these views when the fragment view is destroyed to prevent memory leaks
     */
    /**
     * Initialize UnifiedToolbar - can be overridden by subclasses for custom behavior
     */
    protected open fun initializeUnifiedToolbar(view: View, tab: SessionState) {
        // Default implementation - subclasses can override
        // This is intentionally empty in the base class to allow subclasses full control
    }

    override fun onDestroyView() {
        super.onDestroyView()

        // Lifecycle-aware features cleaned up automatically
        webContentPositionManager?.destroy()
        webContentPositionManager = null
        _binding?.engineView?.setActivityContext(null)
        _browserInteractor = null
        _unifiedToolbar = null
        _binding = null
    }

    companion object {
        private const val KEY_CUSTOM_TAB_SESSION_ID = "custom_tab_session_id"
        private const val REQUEST_KEY_PROMPT_PERMISSIONS = "promptFeature"
        private const val REQUEST_CODE_DOWNLOAD_PERMISSIONS = 1
        private const val REQUEST_CODE_PROMPT_PERMISSIONS = 2
        private const val REQUEST_CODE_APP_PERMISSIONS = 3
        private const val REQUEST_CODE_QR_PERMISSIONS = 4
    }

    override fun onAccessibilityStateChanged(enabled: Boolean) {
        // Toolbar behavior is now handled by UnifiedToolbar
        // No action needed here as UnifiedToolbar handles scroll behavior internally
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        // Dismiss menu from unified toolbar's browser toolbar
        unifiedToolbar?.getBrowserToolbar()?.dismissMenu()
    }

    // This method is called in response to native web extension messages from
    // content scripts (e.g. the reader view extension). By the time these
    // messages are processed the fragment/view may no longer be attached.
    internal fun safeInvalidateBrowserToolbarView() {
        context?.let {
            unifiedToolbar?.getBrowserToolbar()?.invalidateActions()
        }
    }
}
