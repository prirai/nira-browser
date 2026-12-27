@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.prirai.android.nira.browser.tabs

import com.prirai.android.nira.ui.components.removeAndDispose
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.BrowsingMode
import com.prirai.android.nira.browser.BrowsingModeManager
import com.prirai.android.nira.browser.tabgroups.UnifiedTabGroupManager
import com.prirai.android.nira.browser.tabs.compose.ProfileSwitcherRow
import com.prirai.android.nira.browser.tabs.compose.TabViewModel
import com.prirai.android.nira.databinding.FragmentTabsBottomSheetBinding
import com.prirai.android.nira.ext.components
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import mozilla.components.browser.state.state.TabSessionState
import mozilla.components.lib.state.ext.flowScoped

/**
 * Modern Compose-based tab switcher displayed as a fullscreen bottom sheet.
 *
 * Features:
 * - List and grid view modes
 * - Tab groups with drag-and-drop
 * - Multi-profile support
 * - Private browsing mode
 * - Tab search
 * - Context menus for tab operations
 *
 * Architecture:
 * - UI: Jetpack Compose (TabSheetListView)
 * - State: TabViewModel with StateFlow
 * - Groups: UnifiedTabGroupManager
 * - Tabs: Mozilla Components Store
 *
 */
class TabsBottomSheetFragment : DialogFragment() {

    private var _binding: FragmentTabsBottomSheetBinding? = null
    private val binding get() = _binding!!

    private lateinit var browsingModeManager: BrowsingModeManager
    private lateinit var unifiedGroupManager: UnifiedTabGroupManager

    private var composeOrderManager: com.prirai.android.nira.browser.tabs.compose.TabOrderManager? = null
    private var tabViewModel: TabViewModel? = null

    // Compose state management
    // Profile whose tabs the sheet is showing; drives the sheet's palette (see TabViewModel).
    private val displayedProfileState = mutableStateOf<String?>(null)
    private val profileStateTrigger = mutableStateOf(0) // Triggers recomposition on profile/mode changes
    private val showMenuState = mutableStateOf(false) // Controls context menu visibility
    private val menuTabState = mutableStateOf<TabSessionState?>(null) // Currently selected tab for menu
    private val menuIsInGroupState = mutableStateOf(false) // Whether selected tab is in a group

    private var isInitializing = true
    private val sectionState = mutableStateOf(com.prirai.android.nira.browser.tabs.compose.TabSheetSection.TABS)


    /** ActivityResultLauncher registered at fragment creation time for profile ZIP import. */
    private val importProfileLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        uri ?: return@registerForActivityResult
        lifecycleScope.launch {
            try {
                val exportManager = com.prirai.android.nira.browser.profile.ProfileExportManager
                    .getInstance(requireContext())
                val imported = exportManager.importProfile(uri)
                profileStateTrigger.value++
                android.widget.Toast.makeText(
                    requireContext(),
                    "Profile \"${imported.profile.name}\" imported (${imported.tabs} tabs)",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                android.widget.Toast.makeText(
                    requireContext(),
                    "Import failed: ${e.message}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    companion object {
        const val TAG = "TabsBottomSheet"
        fun newInstance() = TabsBottomSheetFragment()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTabsBottomSheetBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = (activity as BrowserActivity)
        browsingModeManager = activity.browsingModeManager
        unifiedGroupManager = UnifiedTabGroupManager.getInstance(requireContext())

        // Switch to the correct profile based on the selected tab's context
        val store = requireContext().components.store
        val selectedTab = store.state.tabs.find { it.id == store.state.selectedTabId }
        if (selectedTab != null) {
            val isPrivate = selectedTab.content.private
            val tabContextId = selectedTab.contextId

            // Switch to correct browsing mode
            if (isPrivate && browsingModeManager.mode != BrowsingMode.Private) {
                browsingModeManager.mode = BrowsingMode.Private
            } else if (!isPrivate && browsingModeManager.mode != BrowsingMode.Normal) {
                browsingModeManager.mode = BrowsingMode.Normal
            }

            // Switch to correct profile for normal mode
            if (!isPrivate) {
                val profileManager =
                    com.prirai.android.nira.browser.profile.ProfileManager.getInstance(requireContext())
                when {
                    tabContextId == null || tabContextId == "profile_default" -> {
                        val defaultProfile = profileManager.getAllProfiles().find { it.id == "default" }
                        if (defaultProfile != null && browsingModeManager.currentProfile.id != "default") {
                            profileManager.setActiveProfile(defaultProfile)
                            browsingModeManager.currentProfile = defaultProfile
                        }
                    }

                    tabContextId.startsWith("profile_") -> {
                        val profileId = tabContextId.removePrefix("profile_")
                        val targetProfile = profileManager.getAllProfiles().find { it.id == profileId }
                        if (targetProfile != null && browsingModeManager.currentProfile.id != profileId) {
                            profileManager.setActiveProfile(targetProfile)
                            browsingModeManager.currentProfile = targetProfile
                        }
                    }
                }
            }
        }

        setupUI()

            composeOrderManager = com.prirai.android.nira.browser.tabs.compose.TabOrderManager.getInstance(
                requireContext(),
                unifiedGroupManager
            )
            setupComposeTabViews()
        profileStateTrigger.value++

        isInitializing = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Use fullscreen dialog style
        setStyle(STYLE_NORMAL, R.style.FullScreenDialogTheme)
    }

    override fun onStart() {
        super.onStart()

        // Make dialog fullscreen
        dialog?.window?.let { window ->
            window.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            // Preserve status bar appearance (don't change icons to black)
            val isDark = com.prirai.android.nira.theme.ThemeManager.isDarkMode(requireContext())
            androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = !isDark
            }

            // Apply window insets for edge-to-edge
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets ->
                val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())

                // The Compose profile pill row applies navigationBarsPadding
                // itself; nothing to inset here anymore.
                insets
            }
        }
    }

    private fun setupUI() {
        // Apply Material 3 theming
        com.prirai.android.nira.theme.ThemeManager.isDarkMode(requireContext())
        val isAmoled = com.prirai.android.nira.theme.ThemeManager.isAmoledActive(requireContext())

        if (isAmoled) {
            dialog?.window?.decorView?.setBackgroundColor(Color.BLACK)
        }

        binding.searchTabFab.setOnClickListener {
            showTabSearch()
        }
        binding.newTabFab.setOnClickListener {
            addNewTab()
        }

    }

    private fun showTabSearch() {
        val searchFragment = TabSearchFragment.newInstance()
        searchFragment.show(parentFragmentManager, TabSearchFragment.TAG)
    }

    private fun switchToProfile(profileId: String, isPrivate: Boolean) {
        if (isInitializing) return

        // Update browsing mode and tabs; the Compose profile pill row
        // recomposes via profileStateTrigger and shows the active pill.
        val profileManager = com.prirai.android.nira.browser.profile.ProfileManager.getInstance(requireContext())
        if (isPrivate) {
            if (!browsingModeManager.mode.isPrivate) {
                browsingModeManager.mode = BrowsingMode.Private
                profileManager.setPrivateMode(true)
                com.prirai.android.nira.browser.profile.ProfileSwitcher
                    .selectOrCreateTab(requireContext(), profileManager.getActiveProfile(), isPrivate = true)
                profileStateTrigger.value++
            }
        } else {
            val profiles = profileManager.getAllProfiles()
            val profile = profiles.find { it.id == profileId }
            if (profile != null && (browsingModeManager.mode.isPrivate || profile.id != browsingModeManager.currentProfile.id)) {
                browsingModeManager.currentProfile = profile
                browsingModeManager.mode = BrowsingMode.Normal
                profileManager.setActiveProfile(profile)
                profileManager.setPrivateMode(false)
                com.prirai.android.nira.browser.profile.ProfileSwitcher
                    .selectOrCreateTab(requireContext(), profile, isPrivate = false)
                profileStateTrigger.value++
            }
        }
    }

    // updateGridDisplay / updateTabsDisplay used to feed a RecyclerView with
    // a TabGridItem list produced by the now-deleted TabsGridAdapter. The
    // grid RecyclerView is still in the layout XML but is permanently GONE
    // (see setupComposeTabViews) - the Compose tab sheet renders everything.
    // The helper methods are gone with the adapter.

    private fun showMoveToProfileDialog(tabIds: List<String>, isGroup: Boolean = false) {
        val profileManager = com.prirai.android.nira.browser.profile.ProfileManager.getInstance(requireContext())
        val profiles = profileManager.getAllProfiles()

        val items = profiles.map { it.name }.toMutableList()
        items.add(getString(com.prirai.android.nira.R.string.private_mode_short))

        val tabWord = if (isGroup) "group" else if (tabIds.size > 1) "tabs" else "tab"

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Move $tabWord to Profile")
            .setItems(items.toTypedArray()) { _, which ->
                val targetProfileId = if (which == items.size - 1) {
                    "private"
                } else {
                    profiles[which].id
                }

                // Migrate tabs
                val migratedCount = profileManager.migrateTabsToProfile(tabIds, targetProfileId)

                // Show confirmation
                android.widget.Toast.makeText(
                    requireContext(),
                    "Moved $migratedCount $tabWord to ${items[which]}",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addNewTab() {
        lifecycleScope.launch {
            val isPrivate = browsingModeManager.mode.isPrivate
            val currentProfile = browsingModeManager.currentProfile
            val contextId = com.prirai.android.nira.browser.profile.BrowserProfile
                .contextIdFor(currentProfile, isPrivate)

            requireContext().components.tabsUseCases.addTab(
                url = "about:homepage",
                private = isPrivate,
                contextId = contextId,
                selectTab = true
            )

            // Post dismiss to avoid touch event recycling crash
            view?.post { dismiss() }
        }
    }

    private fun showProfileCreateDialog() {
        val composeView = androidx.compose.ui.platform.ComposeView(requireContext())
        val userPreferences = com.prirai.android.nira.preferences.UserPreferences(requireContext())
        val themeChoice =
            com.prirai.android.nira.settings.ThemeChoice.entries.toTypedArray()[userPreferences.appThemeChoice]
        val isDark = when (themeChoice) {
            com.prirai.android.nira.settings.ThemeChoice.DARK -> true
            com.prirai.android.nira.settings.ThemeChoice.LIGHT -> false
            com.prirai.android.nira.settings.ThemeChoice.SYSTEM ->
                requireContext().resources.configuration.uiMode and
                        android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                        android.content.res.Configuration.UI_MODE_NIGHT_YES
        }

        composeView.setContent {
            com.prirai.android.nira.ui.theme.NiraTheme(
                darkTheme = isDark,
                isPrivateMode = browsingModeManager.mode == BrowsingMode.Private,
                amoledMode = userPreferences.amoledMode,
                dynamicColor = userPreferences.dynamicColors
            ) {
                com.prirai.android.nira.browser.profile.ProfileCreateDialog(
                    onDismiss = {
                        composeView.removeAndDispose()
                    },
                    onConfirm = { name, color, secondaryColor, emoji ->
                        val profileManager =
                            com.prirai.android.nira.browser.profile.ProfileManager.getInstance(requireContext())
                        val newProfile = profileManager.createProfile(name, color, emoji, secondaryColor)

                        profileStateTrigger.value++

                        browsingModeManager.currentProfile = newProfile
                        browsingModeManager.mode = BrowsingMode.Normal
                        composeView.removeAndDispose()
                    },
                    onImport = {
                        composeView.removeAndDispose()
                        importProfileLauncher.launch("*/*")
                    }
                )
            }
        }

        (binding.root as ViewGroup).addView(composeView)
    }

    private fun showProfileEditDialog(profile: com.prirai.android.nira.browser.profile.BrowserProfile) {
        val composeView = androidx.compose.ui.platform.ComposeView(requireContext())
        val userPreferences = com.prirai.android.nira.preferences.UserPreferences(requireContext())
        val themeChoice =
            com.prirai.android.nira.settings.ThemeChoice.entries.toTypedArray()[userPreferences.appThemeChoice]
        val isDark = when (themeChoice) {
            com.prirai.android.nira.settings.ThemeChoice.DARK -> true
            com.prirai.android.nira.settings.ThemeChoice.LIGHT -> false
            com.prirai.android.nira.settings.ThemeChoice.SYSTEM ->
                requireContext().resources.configuration.uiMode and
                        android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                        android.content.res.Configuration.UI_MODE_NIGHT_YES
        }

        composeView.setContent {
            com.prirai.android.nira.ui.theme.NiraTheme(
                darkTheme = isDark,
                isPrivateMode = browsingModeManager.mode == BrowsingMode.Private,
                amoledMode = userPreferences.amoledMode,
                dynamicColor = userPreferences.dynamicColors
            ) {
                com.prirai.android.nira.browser.profile.ProfileEditDialog(
                    profile = profile,
                    onDismiss = {
                        composeView.removeAndDispose()
                    },
                    onConfirm = { name, color, secondaryColor, emoji ->
                        val profileManager =
                            com.prirai.android.nira.browser.profile.ProfileManager.getInstance(requireContext())
                        val updatedProfile = profile.copy(name = name, color = color, secondaryColor = secondaryColor, emoji = emoji)
                        profileManager.updateProfile(updatedProfile)

                        if (profile.id == browsingModeManager.currentProfile.id) {
                            browsingModeManager.currentProfile = updatedProfile
                        }

                        profileStateTrigger.value++

                        composeView.removeAndDispose()
                    },
                    onDelete = {
                        val profileManager =
                            com.prirai.android.nira.browser.profile.ProfileManager.getInstance(requireContext())

                        if (profile.id == browsingModeManager.currentProfile.id) {
                            browsingModeManager.currentProfile =
                                profileManager.getDefaultProfile()
                        }

                        profileManager.deleteProfile(profile.id)

                        profileStateTrigger.value++
                        composeView.removeAndDispose()
                    },
                    onExport = {
                        composeView.removeAndDispose()
                        lifecycleScope.launch {
                            try {
                                val exportManager = com.prirai.android.nira.browser.profile.ProfileExportManager
                                    .getInstance(requireContext())
                                val zipUri = exportManager.exportProfile(profile)
                                val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                    type = "application/zip"
                                    putExtra(android.content.Intent.EXTRA_STREAM, zipUri)
                                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                startActivity(
                                    android.content.Intent.createChooser(shareIntent, "Share Profile")
                                )
                            } catch (e: Exception) {
                                android.widget.Toast.makeText(
                                    requireContext(),
                                    "Export failed: ${e.message}",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                )
            }
        }

        (binding.root as ViewGroup).addView(composeView)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        
        // Notify that the tab sheet was dismissed to trigger auto-scroll in tab bar
        com.prirai.android.nira.browser.tabs.compose.TabSheetStateManager.notifyTabSheetDismissed()
        
        _binding = null
    }

    // ============ NEW FLAT ADAPTER SYSTEM ============

    private fun setupComposeTabViews() {
        // Hide RecyclerView
        // Hide the RecyclerView anchors - the Compose tab sheet renders
        // everything; tabsRecyclerView stays as the ComposeView's layout
        // anchor (parent + LayoutParams).
        binding.tabsRecyclerView.visibility = View.GONE

        // Find parent container
        val container = binding.tabsRecyclerView.parent as? ViewGroup ?: return

        // Remove existing compose view if any
        container.findViewWithTag<androidx.compose.ui.platform.ComposeView>("tabs_compose")?.let {
            container.removeView(it)
        }

        // Add ComposeView
        val composeView = androidx.compose.ui.platform.ComposeView(requireContext()).apply {
            tag = "tabs_compose"
            setContent {
                // Read AMOLED preference
                val prefs = com.prirai.android.nira.preferences.UserPreferences(requireContext())
                val isAmoledActive = prefs.amoledMode
                
                // Recolor only once the new profile's tabs are on screen, so the
                // palette and the list change together.
                val displayed by displayedProfileState
                val profilesVersion by com.prirai.android.nira.browser.profile.ProfileManager
                    .getInstance(requireContext()).profilesVersion.collectAsState()
                val displayedPrivate = displayed?.let { it == "private" }
                    ?: com.prirai.android.nira.ui.theme.rememberPrivateMode()
                val displayedProfile = remember(displayed, profilesVersion) {
                    displayed?.takeIf { it != "private" }?.let { id ->
                        com.prirai.android.nira.browser.profile.ProfileManager
                            .getInstance(requireContext()).getAllProfiles().find { it.id == id }
                    }
                }
                com.prirai.android.nira.ui.theme.NiraTheme(
                    isPrivateMode = displayedPrivate,
                    amoledMode = isAmoledActive,
                    profileOverride = displayedProfile
                ) {
                    ComposeTabContent()
                }
            }
        }

        // Add to container with same layout params as RecyclerView
        val layoutParams = binding.tabsRecyclerView.layoutParams
        composeView.layoutParams = layoutParams
        container.addView(composeView)
    }

    @Composable
    private fun ComposeTabContent() {
        // Menu state
        val showMenu by showMenuState
        val menuTab by menuTabState
        val menuIsInGroup by menuIsInGroupState

        // Create ViewModel once and store it. TabViewModel.closeTab() now
        // performs removal + undo via TabsUseCases + UndoMiddleware directly,
        // so onTabRemove / onTabRestore glue is no longer needed here.
        val viewModel = remember {
            TabViewModel(requireContext(), unifiedGroupManager).also {
                tabViewModel = it
                // Switches profile/mode, selects the moved tab and closes the sheet
                it.onTabsMoved = { newTabId -> handleTabClickCompose(newTabId) }
            }
        }

        LaunchedEffect(viewModel) {
            viewModel.displayedProfileId.collect { displayedProfileState.value = it }
        }

        // Load tabs for current profile - trigger recomposition on profile/mode changes
        val trigger by profileStateTrigger
        LaunchedEffect(trigger) {
            val store = requireContext().components.store

            // Resolved at every emission, not captured: a switch changes the
            // browsing mode before the store re-emits, and a stale capture would
            // reload the previous profile's tabs mid-switch.
            fun reload(state: mozilla.components.browser.state.state.BrowserState) {
                val isPrivateMode = browsingModeManager.mode.isPrivate
                val currentProfile = browsingModeManager.currentProfile
                val profileId = if (isPrivateMode) "private" else currentProfile.id
                val filteredTabs = state.tabs.filter {
                    com.prirai.android.nira.browser.profile.BrowserProfile.tabMatches(it, currentProfile.id, isPrivateMode)
                }
                viewModel.loadTabsForProfile(profileId, filteredTabs, state.selectedTabId)
            }

            launch {
                store.flowScoped(viewLifecycleOwner, Dispatchers.Main) { flow ->
                    flow.collect { state -> reload(state) }
                }
            }

            launch {
                unifiedGroupManager.groupEvents.collect { reload(store.state) }
            }
        }

        Scaffold { paddingValues ->
            val tabs by viewModel.tabs.collectAsState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                val section by sectionState
                var selectingTabs by remember { mutableStateOf(false) }
                // Synced tabs belong to the one profile the account is linked to.
                val boundSyncProfile by com.prirai.android.nira.browser.sync.FxaSyncManager
                    .getInstance(requireContext()).syncProfileId.collectAsState()
                val showSynced = (viewModel.currentProfileId.collectAsState().value ?: "default") == boundSyncProfile
                if (!browsingModeManager.mode.isPrivate && !(selectingTabs && section == com.prirai.android.nira.browser.tabs.compose.TabSheetSection.TABS)) {
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        val extras = listOf(
                            Triple(R.string.tab_sheet_history, mozilla.components.ui.icons.R.drawable.mozac_ic_history_24) {
                                com.prirai.android.nira.history.HistoryDialogFragment.show(parentFragmentManager)
                            },
                            Triple(R.string.tab_sheet_bookmarks, mozilla.components.ui.icons.R.drawable.mozac_ic_bookmark_24) {
                                com.prirai.android.nira.browser.bookmark.ui.BookmarksDialogFragment.newInstance()
                                    .show(parentFragmentManager, "bookmarks")
                            },
                        )
                        val entries = listOfNotNull(
                            Triple(com.prirai.android.nira.browser.tabs.compose.TabSheetSection.TABS, R.string.tab_sheet_tabs, mozilla.components.ui.icons.R.drawable.mozac_ic_tab_tray_24),
                            Triple(com.prirai.android.nira.browser.tabs.compose.TabSheetSection.RECENTLY_CLOSED, R.string.tab_sheet_recently_closed, mozilla.components.ui.icons.R.drawable.mozac_ic_delete_24),
                            Triple(com.prirai.android.nira.browser.tabs.compose.TabSheetSection.SYNCED, R.string.tab_sheet_synced, mozilla.components.ui.icons.R.drawable.mozac_ic_cloud_24)
                                .takeIf { showSynced },
                        )
                        entries.forEachIndexed { i, (value, label, icon) ->
                            SegmentedButton(
                                selected = section == value,
                                onClick = { sectionState.value = value },
                                shape = SegmentedButtonDefaults.itemShape(index = i, count = entries.size + extras.size),
                                icon = {},
                            ) {
                                Icon(
                                    painter = androidx.compose.ui.res.painterResource(icon),
                                    contentDescription = stringResource(label),
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                        extras.forEachIndexed { j, (label, icon, open) ->
                            SegmentedButton(
                                selected = false,
                                onClick = open,
                                shape = SegmentedButtonDefaults.itemShape(index = entries.size + j, count = entries.size + extras.size),
                                icon = {},
                            ) {
                                Icon(
                                    painter = androidx.compose.ui.res.painterResource(icon),
                                    contentDescription = stringResource(label),
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                    }
                } else if (section != com.prirai.android.nira.browser.tabs.compose.TabSheetSection.TABS) {
                    sectionState.value = com.prirai.android.nira.browser.tabs.compose.TabSheetSection.TABS
                }
                if (!showSynced && section == com.prirai.android.nira.browser.tabs.compose.TabSheetSection.SYNCED) {
                    sectionState.value = com.prirai.android.nira.browser.tabs.compose.TabSheetSection.TABS
                }

                // Wrapper Box to hold tabs and menu overlay
                Box(
                    modifier = Modifier.weight(1f)
                ) {
                    if (section == com.prirai.android.nira.browser.tabs.compose.TabSheetSection.RECENTLY_CLOSED) {
                        com.prirai.android.nira.browser.tabs.compose.RecentlyClosedSheet(
                            profileId = browsingModeManager.currentProfile.id,
                            isPrivate = false,
                            onRestored = { dismiss() },
                        )
                    } else if (section == com.prirai.android.nira.browser.tabs.compose.TabSheetSection.SYNCED) {
                        com.prirai.android.nira.browser.tabs.compose.SyncedTabsSheet(onOpen = { url ->
                            requireContext().components.tabsUseCases.addTab(
                                url = url,
                                selectTab = true,
                                contextId = com.prirai.android.nira.browser.profile.BrowserProfile
                                    .contextIdFor(browsingModeManager.currentProfile.id),
                            )
                            dismiss()
                        })
                    } else {
                    // Keyed on the profile so a switch swaps the list outright instead
                    // of animating one profile's rows into another's.
                    val listProfileId by viewModel.currentProfileId.collectAsState()
                    androidx.compose.runtime.key(listProfileId) {
                        com.prirai.android.nira.browser.tabs.tree.TabTreeSheet(
                            viewModel = viewModel,
                            profileId = listProfileId ?: "default",
                            onTabClick = ::handleTabClickCompose,
                            onMoveToProfile = { ids -> showMoveToProfileDialog(ids) },
                            onSelectingChange = { selectingTabs = it },
                            onNewChildTab = { parentId ->
                                val store = requireContext().components.store
                                val parent = store.state.tabs.find { it.id == parentId }
                                requireContext().components.tabsUseCases.addTab(
                                    url = "about:homepage",
                                    selectTab = true,
                                    parentId = parentId,
                                    private = parent?.content?.private ?: false,
                                    contextId = parent?.contextId,
                                )
                                dismiss()
                            },
                        )
                    }
                    }

                    // Menu overlay - shows at bottom when tab is long-pressed
                    if (showMenu && menuTab != null) {
                        // Clickable background to dismiss menu when clicking outside
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(
                                    indication = null,
                                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                                ) {
                                    showMenuState.value = false
                                    menuTabState.value = null
                                }
                        )

                        TabContextMenu(
                            tab = menuTab!!,
                            isInGroup = menuIsInGroup,
                            onDismiss = {
                                showMenuState.value = false
                                menuTabState.value = null
                            },
                            onMoveToProfile = {
                                showMoveToProfileDialog(listOf(menuTab!!.id))
                                showMenuState.value = false
                                menuTabState.value = null
                            },
                            onRemoveFromGroup = {
                                lifecycleScope.launch {
                                    tabViewModel?.removeTabFromGroup(menuTab!!.id)
                                }
                                showMenuState.value = false
                                menuTabState.value = null
                            },
                            modifier = Modifier
                                .align(androidx.compose.ui.Alignment.BottomCenter)
                                .fillMaxWidth()
                        )
                    }
                }

                // Profile switcher - the Compose pill row replaces the old
                // MergedProfileButton LinearLayout; hidden while the
                // long-press menu overlay is up.
                if (!showMenu) {
                    val trigger by profileStateTrigger
                    val profiles = remember(trigger) {
                        com.prirai.android.nira.browser.profile.ProfileManager
                            .getInstance(requireContext())
                            .getAllProfiles()
                    }
                    val isPrivateMode = browsingModeManager.mode == BrowsingMode.Private
                    ProfileSwitcherRow(
                        profiles = profiles,
                        currentProfileId = browsingModeManager.currentProfile.id,
                        isPrivateMode = isPrivateMode,
                        onProfileClick = { profile -> switchToProfile(profile.id, false) },
                        onProfileLongClick = { profile -> showProfileEditDialog(profile) },
                        onPrivateClick = { switchToProfile("private", true) },
                        onAddClick = { showProfileCreateDialog() },
                    )
                }
            }
        }
    }

    private fun handleTabClickCompose(tabId: String) {
        lifecycleScope.launch {
            // Get the tab to check its context
            val store = requireContext().components.store
            val tab = store.state.tabs.find { it.id == tabId }

            if (tab != null) {
                // Switch profile/mode if needed based on tab's context
                val isPrivate = tab.content.private
                val tabContextId = tab.contextId

                if (isPrivate) {
                    // Switch to private mode
                    if (browsingModeManager.mode != BrowsingMode.Private) {
                        browsingModeManager.mode = BrowsingMode.Private
                    }
                } else {
                    // Switch to normal mode and determine profile
                    if (browsingModeManager.mode != BrowsingMode.Normal) {
                        browsingModeManager.mode = BrowsingMode.Normal
                    }

                    // Switch profile if needed
                    val profileManager =
                        com.prirai.android.nira.browser.profile.ProfileManager.getInstance(requireContext())
                    when {
                        tabContextId == null || tabContextId == "profile_default" -> {
                            // Default profile
                            val defaultProfile = profileManager.getAllProfiles().find { it.id == "default" }
                            if (defaultProfile != null && browsingModeManager.currentProfile.id != "default") {
                                profileManager.setActiveProfile(defaultProfile)
                                browsingModeManager.currentProfile = defaultProfile
                            }
                        }

                        tabContextId.startsWith("profile_") -> {
                            // Other profile
                            val profileId = tabContextId.removePrefix("profile_")
                            val targetProfile = profileManager.getAllProfiles().find { it.id == profileId }
                            if (targetProfile != null && browsingModeManager.currentProfile.id != profileId) {
                                profileManager.setActiveProfile(targetProfile)
                                browsingModeManager.currentProfile = targetProfile
                            }
                        }
                    }
                }
            }

            requireContext().components.tabsUseCases.selectTab(tabId)
            dismiss()
        }
    }

    private fun handleTabCloseCompose(tabId: String) {
        tabViewModel?.closeTab(tabId)
    }

    private fun handleTabLongPressCompose(tab: TabSessionState, isInGroup: Boolean) {
        // Show menu in place of profile switcher
        menuTabState.value = tab
        menuIsInGroupState.value = isInGroup
        showMenuState.value = true
    }

    @Composable
    private fun TabContextMenu(
        tab: TabSessionState,
        isInGroup: Boolean,
        onDismiss: () -> Unit,
        onMoveToProfile: () -> Unit,
        onRemoveFromGroup: () -> Unit,
        modifier: Modifier = Modifier
    ) {
        androidx.compose.animation.AnimatedVisibility(
            visible = true,
            enter = androidx.compose.animation.slideInVertically(
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
            ) { it } + androidx.compose.animation.fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = androidx.compose.animation.slideOutVertically(
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()
            ) { it } + androidx.compose.animation.fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            modifier = modifier
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                Column(
                    modifier = Modifier.padding(8.dp)
                ) {
                    // Tab title
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = tab.content.title.ifEmpty { stringResource(R.string.tab) },
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = androidx.compose.material.icons.Icons.Default.Close,
                                contentDescription = stringResource(R.string.close_menu)
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp)
                    )

                    // Menu options
                    if (isInGroup) {
                        MenuOption(
                            icon = androidx.compose.material.icons.Icons.Default.Clear,
                            text = stringResource(R.string.remove_from_island),
                            onClick = onRemoveFromGroup
                        )
                    }

                    MenuOption(
                        icon = androidx.compose.material.icons.Icons.Default.AccountCircle,
                        text = stringResource(R.string.move_to_profile),
                        onClick = onMoveToProfile
                    )

                    MenuOption(
                        icon = androidx.compose.material.icons.Icons.Default.Close,
                        text = stringResource(R.string.menu_close_tab),
                        onClick = {
                            handleTabCloseCompose(tab.id)
                            onDismiss()
                        },
                        contentColor = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }

    @Composable
    private fun MenuOption(
        icon: androidx.compose.ui.graphics.vector.ImageVector,
        text: String,
        onClick: () -> Unit,
        contentColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface
    ) {
        ListItem(
            headlineContent = {
                Text(
                    text = text,
                    color = contentColor
                )
            },
            leadingContent = {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = contentColor
                )
            },
            modifier = Modifier.clickable(onClick = onClick)
        )
    }
}
