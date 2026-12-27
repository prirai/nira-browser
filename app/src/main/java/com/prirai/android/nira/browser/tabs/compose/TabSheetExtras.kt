package com.prirai.android.nira.browser.tabs.compose

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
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
    val tabs = closed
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
    val deviceId: String? = null,
    val canCloseTabs: Boolean = false,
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
    val closedRemotely = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    val expanded = remember { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }

    if (!signedIn) {
        EmptyMessage(stringResource(R.string.synced_tabs_sign_in))
        return
    }


    val devices by produceState<List<SyncedDevice>?>(initialValue = null, refreshKey) {
        value = withContext(Dispatchers.IO) {
            try {
                val constellation = syncManager.accountManager.authenticatedAccount()?.deviceConstellation()
                // The cached constellation state is empty until devices are fetched.
                runCatching { constellation?.refreshDevices() }
                val others = constellation?.state()?.otherDevices.orEmpty().associateBy { it.id }
                components.remoteTabsStorage.getAll().map { (client, tabs) ->
                    SyncedDevice(
                        name = others[client.id]?.displayName ?: context.getString(R.string.synced_tabs_unknown_device),
                        deviceId = client.id,
                        canCloseTabs = others[client.id]?.capabilities
                            ?.contains(mozilla.components.concept.sync.DeviceCapability.CLOSE_TABS) == true,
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
                    val open = expanded[device.name] == true
                    item(key = "device-$d") {
                        NiraCardRow(
                            title = device.name,
                            isTopRow = true,
                            isBottomRow = !open,
                            showDivider = open,
                            minRowHeight = 56.dp,
                            dividerIndent = 16.dp,
                            onClick = { expanded[device.name] = !open },
                            subtitle = {
                                Text(
                                    text = pluralStringResource(R.plurals.synced_tabs_count, device.tabs.size, device.tabs.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            trailing = {
                                Icon(
                                    if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                )
                            },
                        )
                        Spacer(Modifier.height(if (open) 0.dp else 8.dp))
                    }
                    if (!open) return@forEachIndexed
                    val visibleTabs = device.tabs.filter { "${device.deviceId}|${it.url}" !in closedRemotely }
                    itemsIndexed(visibleTabs, key = { i, _ -> "synced-$d-$i" }) { index, entry ->
                        NiraCardRow(
                            title = entry.title.ifBlank { entry.url },
                            isTopRow = false,
                            isBottomRow = index == visibleTabs.lastIndex,
                            showDivider = index != visibleTabs.lastIndex,
                            minRowHeight = 56.dp,
                            dividerIndent = 60.dp,
                            onClick = { onOpen(entry.url) },
                            leading = { FaviconImageFromUrl(url = entry.url, title = entry.title) },
                            trailing = if (device.canCloseTabs && device.deviceId != null) {
                                {
                                    IconButton(onClick = {
                                        closedRemotely += "${device.deviceId}|${entry.url}"
                                        scope.launch(Dispatchers.IO) {
                                            runCatching {
                                                syncManager.accountManager.authenticatedAccount()?.deviceConstellation()
                                                    ?.sendCommandToDevice(
                                                        device.deviceId,
                                                        mozilla.components.concept.sync.DeviceCommandOutgoing.CloseTab(listOf(entry.url)),
                                                    )
                                            }
                                        }
                                    }) {
                                        Icon(
                                            Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.synced_tabs_close_remote),
                                        )
                                    }
                                }
                            } else null,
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
                        if (index == visibleTabs.lastIndex) Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}
