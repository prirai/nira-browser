package com.prirai.android.nira.integration

import android.app.Activity
import android.content.Intent
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.IntentReceiverActivity
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.browser.profile.ProfileManager
import mozilla.components.browser.state.selector.findTab
import mozilla.components.browser.state.selector.findTabOrCustomTab
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.HitResult
import mozilla.components.feature.contextmenu.ContextMenuCandidate
import mozilla.components.feature.tabs.TabsUseCases
import mozilla.components.feature.contextmenu.R
import mozilla.components.feature.contextmenu.DefaultSelectionActionDelegate
import mozilla.components.feature.search.BrowserStoreSearchAdapter
import mozilla.components.feature.search.SearchFeature
import mozilla.components.support.ktx.android.content.call
import mozilla.components.support.ktx.android.content.email
import mozilla.components.support.ktx.android.content.share

/**
 * Text-selection and selection-search support for surfaces that are not the main browser
 * (custom tabs, PWAs), where the selected tab is not the one showing the page.
 */
object CustomSurfaceSupport {
    /** Brings the main browser forward, showing whatever tab was just selected there. */
    fun openMainBrowser(context: android.content.Context) {
        context.startActivity(
            Intent(context, IntentReceiverActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                putExtra(BrowserActivity.OPEN_TO_BROWSER, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }

    private fun HitResult.httpLink(): String? {
        val link = when (this) {
            is HitResult.IMAGE_SRC -> uri
            is HitResult.UNKNOWN -> src
            else -> return null
        }
        return link.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    /** Open a link in the main browser, as a normal or private tab. */
    fun openLinkCandidate(
        context: android.content.Context,
        tabsUseCases: TabsUseCases,
        store: BrowserStore,
        sourceTabId: String,
        private: Boolean,
    ) = ContextMenuCandidate(
        id = if (private) "nira.custom.open_private" else "nira.custom.open_tab",
        label = context.getString(
            if (private) R.string.mozac_feature_contextmenu_open_link_in_private_tab
            else R.string.mozac_feature_contextmenu_open_link_in_new_tab
        ),
        showFor = { _, hit -> hit.httpLink() != null },
        action = { _, hit ->
            hit.httpLink()?.let { link ->
                // Land in the profile the PWA / custom tab belongs to.
                val contextId = if (private) null else
                    store.state.findTabOrCustomTab(sourceTabId)?.contextId
                val newTabId = tabsUseCases.addTab(
                    link, selectTab = true, private = private, contextId = contextId
                )
                store.state.findTab(newTabId)?.let { ProfileManager.getInstance(context).syncToTab(it) }
                openMainBrowser(context)
            }
        },
    )

    fun selectionDelegate(activity: Activity, store: BrowserStore, tabId: String) =
        DefaultSelectionActionDelegate(
            BrowserStoreSearchAdapter(store, tabId),
            activity.resources,
            { activity.share(it) },
            { activity.email(it) },
            { activity.call(it) },
        )

    /** Selection "Search" opens the query as a new tab in the main browser. */
    fun searchFeature(activity: Activity, store: BrowserStore, tabId: String) =
        SearchFeature(store, tabId) { request, _ ->
            val useCases = activity.components.searchUseCases
            val useCase = if (request.isPrivate) useCases.newPrivateTabSearch else useCases.newTabSearch
            useCase.invoke(request.query)
            activity.startActivity(
                Intent(activity, IntentReceiverActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    putExtra(BrowserActivity.OPEN_TO_BROWSER, true)
                }
            )
        }
}
