package com.prirai.android.nira.browser.tabs.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.browser.sync.FxaSyncManager
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraSectionHeader
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mozilla.components.browser.state.action.RecentlyClosedAction
import mozilla.components.lib.state.ext.observeAsComposableState

/** What the tab sheet is currently listing. */
enum class TabSheetSection { TABS, RECENTLY_CLOSED, SYNCED }

@Composable
private fun EmptyMessage(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** Closed tabs of the profile/mode currently shown in the sheet, newest first. */
@Composable
fun RecentlyClosedSheet(profileId: String, isPrivate: Boolean, onRestored: () -> Unit) {
    val context = LocalContext.current
    val components = context.components
    val scope = rememberCoroutineScope()
    val closed by components.store.observeAsComposableState { state ->
        state.closedTabs.filter {
            it.private == isPrivate && (isPrivate || BrowserProfile.profileIdOf(it.contextId) == profileId)
        }
    }
    val tabs = closed ?: emptyList()
    if (tabs.isEmpty()) {
        EmptyMessage(stringResource(R.string.recently_closed_empty))
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "clear") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = {
                    tabs.forEach { components.store.dispatch(RecentlyClosedAction.RemoveClosedTabAction(it)) }
                }) { Text(stringResource(R.string.recently_closed_clear)) }
            }
        }
        itemsIndexed(tabs, key = { _, tab -> "closed-${tab.id}" }) { index, tab ->
            NiraCardRow(
                title = tab.title.ifBlank { tab.url },
                isTopRow = index == 0,
                isBottomRow = index == tabs.lastIndex,
                showDivider = index != tabs.lastIndex,
                minRowHeight = 56.dp,
                dividerIndent = 60.dp,
                onClick = {
                    scope.launch {
                        components.tabsUseCases.restore(
                            tab,
                            components.recentlyClosedTabsStorage.engineStateStorage(),
                        )
                        components.store.dispatch(RecentlyClosedAction.RemoveClosedTabAction(tab))
                        onRestored()
                    }
                },
                leading = { FaviconImageFromUrl(url = tab.url, title = tab.title) },
                subtitle = {
                    Text(
                        text = tab.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                },
                trailing = {
                    IconButton(onClick = {
                        components.store.dispatch(RecentlyClosedAction.RemoveClosedTabAction(tab))
                    }) { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cancel)) }
                },
            )
        }
    }
}

private data class SyncedDevice(
    val name: String,
    val tabs: List<mozilla.components.browser.storage.sync.TabEntry>,
)

/** Tabs open on the user's other Firefox Account devices. */
@Composable
fun SyncedTabsSheet(onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val components = context.components
    val scope = rememberCoroutineScope()
    val syncManager = remember { FxaSyncManager.getInstance(context) }
    val signedIn by syncManager.isSignedIn.collectAsState()
    var refreshKey by remember { mutableIntStateOf(0) }
    var syncing by remember { mutableStateOf(false) }

    if (!signedIn) {
        EmptyMessage(stringResource(R.string.synced_tabs_sign_in))
        return
    }


    val devices by produceState<List<SyncedDevice>?>(initialValue = null, refreshKey) {
        value = withContext(Dispatchers.IO) {
            try {
                val names = syncManager.accountManager.authenticatedAccount()?.deviceConstellation()
                    ?.state()?.otherDevices.orEmpty().associate { it.id to it.displayName }
                components.remoteTabsStorage.getAll().map { (client, tabs) ->
                    SyncedDevice(
                        name = names[client.id] ?: context.getString(R.string.synced_tabs_unknown_device),
                        tabs = tabs.sortedByDescending { it.lastUsed }.mapNotNull { it.active() },
                    )
                }.filter { it.tabs.isNotEmpty() }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(
                enabled = !syncing,
                onClick = {
                    scope.launch {
                        syncing = true
                        syncManager.triggerSync()
                        syncing = false
                        refreshKey++
                    }
                },
            ) {
                Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                Text(stringResource(if (syncing) R.string.syncing else R.string.sync_now))
            }
        }
        val list = devices
        when {
            list == null -> Unit
            list.isEmpty() -> EmptyMessage(stringResource(R.string.synced_tabs_empty))
            else -> LazyColumn(Modifier.fillMaxSize()) {
                list.forEachIndexed { d, device ->
                    item(key = "device-$d") { NiraSectionHeader(title = device.name) }
                    itemsIndexed(device.tabs, key = { i, _ -> "synced-$d-$i" }) { index, entry ->
                        NiraCardRow(
                            title = entry.title.ifBlank { entry.url },
                            isTopRow = index == 0,
                            isBottomRow = index == device.tabs.lastIndex,
                            showDivider = index != device.tabs.lastIndex,
                            minRowHeight = 56.dp,
                            dividerIndent = 60.dp,
                            onClick = { onOpen(entry.url) },
                            leading = { FaviconImageFromUrl(url = entry.url, title = entry.title) },
                            subtitle = {
                                Text(
                                    text = entry.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
