@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.prirai.android.nira.feeds

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraEmptyState
import com.prirai.android.nira.ui.components.NiraListProgress
import com.prirai.android.nira.ui.components.NiraSearchField
import com.prirai.android.nira.ui.components.NiraSectionHeader
import com.prirai.android.nira.ui.components.NiraSelectionBar
import com.prirai.android.nira.ui.components.NiraSheetHeader
import com.prirai.android.nira.ui.components.NiraWindowDialogFragment
import kotlinx.coroutines.launch
import mozilla.components.browser.state.selector.selectedTab

/** Subscribe to the current page's feed, add one by URL, and manage subscriptions. */
class FeedsDialogFragment : NiraWindowDialogFragment() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    @Composable
    override fun WindowContent() {
        val context = LocalContext.current
        val store = remember { FeedStore.getInstance(context) }
        val scope = rememberCoroutineScope()
        val pageUrl = remember { context.components.store.state.selectedTab?.content?.url.orEmpty() }

        var subs by remember { mutableStateOf(store.all()) }
        var found by remember { mutableStateOf<List<FeedLink>?>(null) }
        var input by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var selectedUrls by remember { mutableStateOf(setOf<String>()) }
        var error by remember { mutableStateOf<String?>(null) }
        val invalid = stringResource(R.string.feeds_invalid)

        LaunchedEffect(Unit) {
            found = if (pageUrl.startsWith("http")) store.discover(pageUrl) else emptyList()
        }

        fun subscribe(url: String) {
            if (busy || url.isBlank()) return
            busy = true
            error = null
            scope.launch {
                val target = if ("://" in url) url else "https://$url"
                val sub = store.subscribe(target)
                    ?: store.discover(target).firstOrNull()?.let { store.subscribe(it.url) }
                if (sub == null) {
                    error = invalid
                } else {
                    subs = store.all()
                    input = ""
                    if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                busy = false
            }
        }

        val selected = subs.filter { it.url in selectedUrls }
        val selecting = selected.isNotEmpty()
        val onPage = found.orEmpty().filter { link -> subs.none { it.url == link.url } }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp, max = 640.dp),
        ) {
            NiraSheetHeader(
                title = stringResource(R.string.feeds),
                onClose = ::dismiss,
                showClose = false,
                actions = {
                    if (subs.isNotEmpty()) {
                        IconButton(onClick = {
                            FeedWorker.checkNow(context)
                            Toast.makeText(context, R.string.feeds_checking, Toast.LENGTH_SHORT).show()
                        }) { Icon(Icons.Rounded.Refresh, stringResource(R.string.feeds_check_now)) }
                    }
                },
            )

            AnimatedContent(targetState = selecting, label = "feedsActionBar", modifier = Modifier.fillMaxWidth()) { isSelecting ->
                if (isSelecting) {
                    val allOn = selected.all { it.notify }
                    NiraSelectionBar(onClear = { selectedUrls = emptySet() }) {
                        IconButton(onClick = {
                            selected.forEach { store.setNotify(it.url, !allOn) }
                            subs = store.all()
                            selectedUrls = emptySet()
                        }) {
                            Icon(
                                if (allOn) Icons.Rounded.NotificationsOff else Icons.Rounded.Notifications,
                                stringResource(if (allOn) R.string.feeds_mute else R.string.feeds_unmute),
                            )
                        }
                        IconButton(onClick = {
                            selected.forEach { store.remove(it.url) }
                            subs = store.all()
                            selectedUrls = emptySet()
                        }) {
                            Icon(
                                Icons.Rounded.Delete,
                                stringResource(R.string.feeds_unsubscribe),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                } else {
                NiraSearchField(
                    query = input,
                    onQueryChange = { input = it; error = null },
                    placeholder = stringResource(R.string.feeds_add_by_url),
                    onSearch = { subscribe(input.trim()) },
                    leadingIcon = {
                        Icon(
                            painterResource(R.drawable.ic_rss), null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingContent = {
                        IconButton(enabled = input.isNotBlank() && !busy, onClick = { subscribe(input.trim()) }) {
                            Icon(Icons.Rounded.Add, stringResource(R.string.feeds_subscribe))
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )
                }
            }
            error?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
            }

            when {
                found == null && subs.isEmpty() -> NiraListProgress()
                onPage.isEmpty() && subs.isEmpty() -> NiraEmptyState(
                    title = stringResource(R.string.feeds_none_on_page),
                    subtitle = stringResource(R.string.feeds_empty_hint),
                    icon = null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 220.dp),
                )
                else -> LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    if (onPage.isNotEmpty()) {
                        item(key = "header-page") { NiraSectionHeader(stringResource(R.string.feeds_on_this_page)) }
                        itemsIndexed(onPage, key = { _, l -> "page-${l.url}" }) { index, link ->
                            NiraCardRow(
                                title = link.title.ifBlank { link.url },
                                isTopRow = index == 0,
                                isBottomRow = index == onPage.lastIndex,
                                showDivider = index != onPage.lastIndex,
                                minRowHeight = 56.dp,
                                dividerIndent = 60.dp,
                                leading = { FeedIcon() },
                                titleOverflow = TextOverflow.MiddleEllipsis,
                                onClick = { subscribe(link.url) },
                                subtitle = { UrlLine(link.url) },
                            )
                        }
                    }
                    if (subs.isNotEmpty()) {
                        item(key = "header-subs") { NiraSectionHeader(stringResource(R.string.feeds_subscriptions)) }
                        itemsIndexed(subs, key = { _, s -> "sub-${s.url}" }) { index, sub ->
                            NiraCardRow(
                                title = sub.title,
                                isTopRow = index == 0,
                                isBottomRow = index == subs.lastIndex,
                                showDivider = index != subs.lastIndex,
                                minRowHeight = 56.dp,
                                dividerIndent = 60.dp,
                                leading = { FeedIcon() },
                                selected = sub.url in selectedUrls,
                                onClick = if (selecting) {
                                    { selectedUrls = if (sub.url in selectedUrls) selectedUrls - sub.url else selectedUrls + sub.url }
                                } else null,
                                onLongClick = { selectedUrls = selectedUrls + sub.url },
                                subtitle = { UrlLine(sub.url) },
                                trailing = {
                                    if (!sub.notify) {
                                        Icon(
                                            Icons.Rounded.NotificationsOff,
                                            stringResource(R.string.feeds_mute),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedIcon() {
    Icon(
        painter = painterResource(R.drawable.ic_rss),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun UrlLine(url: String) {
    Text(
        text = url,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.MiddleEllipsis,
    )
}
