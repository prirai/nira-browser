package com.prirai.android.nira.components.toolbar

import mozilla.components.support.ktx.android.content.share
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.BrowserAnimator
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.sync.SendTabBottomSheetFragment
import com.prirai.android.nira.browser.history.TabHistoryBottomSheet
import com.prirai.android.nira.browser.history.TabHistoryMode
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.settings.activity.SettingsActivity
import com.prirai.android.nira.ssl.showSslDialog
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.action.TranslationsAction
import mozilla.components.browser.state.selector.findCustomTabOrSelectedTab
import mozilla.components.browser.state.selector.selectedTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.EngineSession.LoadUrlFlags


interface BrowserToolbarMenuController {
    fun handleToolbarItemInteraction(item: ToolbarMenu.Item)
}

class DefaultBrowserToolbarMenuController(
    private val store: BrowserStore,
    private val activity: BrowserActivity,
    private val navController: NavController,
    private val findInPageLauncher: () -> Unit,
    private val browserAnimator: BrowserAnimator,
    private val customTabSessionId: String?
) : BrowserToolbarMenuController {

    private val currentSession
        get() = store.state.findCustomTabOrSelectedTab(customTabSessionId)

    /** Shows the profile dialog, then installs the current page as a PWA or a custom app. */
    private fun installAsApp(appType: String) {
        val session = currentSession ?: return
        com.prirai.android.nira.webapp.WebAppInstallDialog(
            context = activity,
            lifecycleOwner = activity,
            appName = session.content.title.takeIf { it.isNotBlank() } ?: session.content.url,
            appUrl = session.content.url,
            defaultProfileId = activity.getCurrentProfileId()
        ) { selectedProfileId ->
            MainScope().launch {
                val icon = activity.components.icons.loadIcon(
                    mozilla.components.browser.icons.IconRequest(url = session.content.url)
                ).await()?.bitmap
                val installed = com.prirai.android.nira.webapp.WebAppInstaller.installPwa(
                    activity, session, null, icon, selectedProfileId, appType
                )
                android.widget.Toast.makeText(
                    activity,
                    activity.getString(if (installed) R.string.app_installed else R.string.web_app_already_installed),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                if (installed && appType == com.prirai.android.nira.webapp.WebAppEntity.TYPE_CUSTOM) {
                    activity.startActivity(
                        Intent(activity, com.prirai.android.nira.webapp.WebAppActivity::class.java).apply {
                            putExtra(com.prirai.android.nira.webapp.WebAppActivity.EXTRA_WEB_APP_URL, session.content.url)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                        }
                    )
                }
            }
        }.show()
    }

    override fun handleToolbarItemInteraction(item: ToolbarMenu.Item) {
        val sessionUseCases = activity.components.sessionUseCases

        when (item) {
            is ToolbarMenu.Item.Back -> {
                if (item.viewHistory) {
                    // Long-press on back: open the tab-history popup (the
                    // long-press view already gave haptic feedback). Shown
                    // only when there is at least one back entry.
                    TabHistoryBottomSheet.showIfAvailable(
                        activity.supportFragmentManager,
                        store,
                        TabHistoryMode.Back,
                        customTabSessionId
                    )
                } else {
                    currentSession?.let {
                        sessionUseCases.goBack.invoke(it.id)
                    }
                }
            }

            is ToolbarMenu.Item.Forward -> {
                if (item.viewHistory) {
                    TabHistoryBottomSheet.showIfAvailable(
                        activity.supportFragmentManager,
                        store,
                        TabHistoryMode.Forward,
                        customTabSessionId
                    )
                } else {
                    currentSession?.let {
                        sessionUseCases.goForward.invoke(it.id)
                    }
                }
            }

            is ToolbarMenu.Item.Reload -> {
                val flags = if (item.bypassCache) {
                    LoadUrlFlags.select(LoadUrlFlags.BYPASS_CACHE)
                } else {
                    LoadUrlFlags.none()
                }

                currentSession?.let {
                    sessionUseCases.reload.invoke(it.id, flags = flags)
                }
            }

            is ToolbarMenu.Item.Stop -> currentSession?.let {
                sessionUseCases.stopLoading.invoke(
                    it.id
                )
            }

            is ToolbarMenu.Item.Settings -> {
                val settings = Intent(activity, SettingsActivity::class.java)
                settings.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                activity.startActivity(settings)
            }

            is ToolbarMenu.Item.RequestDesktop -> {
                currentSession?.let {
                    sessionUseCases.requestDesktopSite.invoke(
                        item.isChecked,
                        it.id
                    )
                }
            }

            is ToolbarMenu.Item.Translate -> {
                val tab = currentSession ?: return
                com.prirai.android.nira.browser.TranslationsBottomSheet.newInstance(tab.id)
                    .show(activity.supportFragmentManager, com.prirai.android.nira.browser.TranslationsBottomSheet.TAG)
            }

            is ToolbarMenu.Item.InstallWebApp -> installAsApp(com.prirai.android.nira.webapp.WebAppEntity.TYPE_PWA)

            is ToolbarMenu.Item.Print -> {
                store.state.selectedTab?.let {
                    store.dispatch(EngineAction.PrintContentAction(it.id))
                }
            }

            is ToolbarMenu.Item.PDF -> {
                activity.components.sessionUseCases.saveToPdf.invoke()
            }

            is ToolbarMenu.Item.AddToHomeScreen -> installAsApp(com.prirai.android.nira.webapp.WebAppEntity.TYPE_CUSTOM)

            is ToolbarMenu.Item.Share -> {
                MainScope().launch {
                    activity.components.store.state.selectedTab?.content?.let {
                        activity.share(it.url, it.title)
                    }
                }
            }

            is ToolbarMenu.Item.FindInPage -> {
                findInPageLauncher()
            }

            is ToolbarMenu.Item.OpenInApp -> {
                val appLinksUseCases = activity.components.appLinksUseCases
                val getRedirect = appLinksUseCases.appLinkRedirect

                currentSession?.let {
                    val redirect = getRedirect.invoke(it.content.url)
                    redirect.appIntent?.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    appLinksUseCases.openAppLink.invoke(redirect.appIntent)
                }
            }

            is ToolbarMenu.Item.Bookmarks -> {
                val bookmarksBottomSheet =
                    com.prirai.android.nira.browser.bookmark.ui.BookmarksDialogFragment.newInstance()
                bookmarksBottomSheet.show(activity.supportFragmentManager, "BookmarksBottomSheet")
            }

            is ToolbarMenu.Item.History -> browserAnimator.captureEngineViewAndDrawStatically {
                com.prirai.android.nira.history.HistoryDialogFragment.show(activity.supportFragmentManager)
            }

            is ToolbarMenu.Item.NewTab -> {
                val profileManager = com.prirai.android.nira.browser.profile.ProfileManager.getInstance(activity)
                val currentProfile = profileManager.getActiveProfile()
                val contextId = com.prirai.android.nira.browser.profile.BrowserProfile
                    .contextIdFor(currentProfile, isPrivate = false)

                activity.components.tabsUseCases.addTab.invoke(
                    "about:homepage",
                    selectTab = true,
                    contextId = contextId
                )
            }

            is ToolbarMenu.Item.NewPrivateTab -> {
                activity.browsingModeManager.mode = com.prirai.android.nira.browser.BrowsingMode.Private
                
                activity.components.tabsUseCases.addTab.invoke(
                    "about:homepage",
                    selectTab = true,
                    private = true,
                    contextId = "private"
                )
            }

            is ToolbarMenu.Item.Security -> {
                activity.showSslDialog()
            }

            is ToolbarMenu.Item.SendTabToDevice -> {
                currentSession?.let { session ->
                    val sheet = SendTabBottomSheetFragment.newInstance(
                        url = session.content.url,
                        title = session.content.title ?: session.content.url
                    )
                    sheet.show(activity.supportFragmentManager, SendTabBottomSheetFragment.TAG)
                }
            }
        }
    }
}
