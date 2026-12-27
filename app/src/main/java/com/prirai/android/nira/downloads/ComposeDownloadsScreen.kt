@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.prirai.android.nira.downloads

import com.prirai.android.nira.torrent.PendingState
import com.prirai.android.nira.torrent.PendingTorrent
import com.prirai.android.nira.torrent.TorrentAddDialog
import com.prirai.android.nira.torrent.TorrentDetailsDialog
import com.prirai.android.nira.torrent.TorrentEngine
import com.prirai.android.nira.torrent.TorrentFormat
import com.prirai.android.nira.torrent.TorrentItem
import com.prirai.android.nira.torrent.TorrentPhase
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.core.content.FileProvider
import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.ui.components.NiraAlertDialog
import com.prirai.android.nira.ui.components.NiraEmptyState
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraSearchField
import com.prirai.android.nira.ui.components.NiraSectionHeader
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import com.prirai.android.nira.ui.components.NiraSelectionBar
import com.prirai.android.nira.ui.components.NiraSheetHeader
import mozilla.components.browser.state.action.DownloadAction
import mozilla.components.browser.state.state.content.DownloadState
import mozilla.components.lib.state.ext.observeAsComposableState
import java.util.UUID

private val ACTIVE_STATUSES = setOf(
    DownloadState.Status.INITIATED,
    DownloadState.Status.DOWNLOADING,
    DownloadState.Status.PAUSED,
)

@Composable
fun DownloadsScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = context.components.store
    val downloadsState by store.observeAsComposableState { it.downloads }
    val downloads = downloadsState
    var query by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var renameTarget by remember { mutableStateOf<DownloadState?>(null) }
    var deleteTargets by remember { mutableStateOf<List<DownloadState>?>(null) }

    val selected = downloads.values.filter { it.id in selectedIds }
    val selectionMode = selected.isNotEmpty()

    val matchesQuery: (DownloadState) -> Boolean = { download ->
        val needle = query.trim()
        needle.isEmpty() ||
            (download.fileName?.contains(needle, ignoreCase = true) == true) ||
            download.url.contains(needle, ignoreCase = true)
    }

    val activeDownloads = downloads.values
        .filter { it.status in ACTIVE_STATUSES && matchesQuery(it) }
        .sortedByDescending { it.createdTime }

    val completedDownloads = downloads.values
        .filter { it.status !in ACTIVE_STATUSES && matchesQuery(it) }
        .sortedByDescending { it.createdTime }

    val torrentEngine = remember { TorrentEngine.getInstance(context) }
    val allTorrents by torrentEngine.items.collectAsState()
    val pendingTorrents by torrentEngine.pending.collectAsState()
    val torrents = allTorrents.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
    val activeThreadMap by ParallelDownloadService.activeThreads.collectAsState()
    var torrentDetails by remember { mutableStateOf<String?>(null) }

    val toggleSelection: (DownloadState) -> Unit = { dl ->
        selectedIds = if (dl.id in selectedIds) selectedIds - dl.id else selectedIds + dl.id
    }
    val startSelection: (DownloadState) -> Unit = { dl -> selectedIds = selectedIds + dl.id }

    // The hosting DownloadsDialogFragment draws the rounded surface; the content draws none.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp, max = 640.dp)
    ) {
        NiraSheetHeader(
            title = stringResource(R.string.downloads_title),
            onClose = onDismiss,
            showClose = false,
            actions = {
                IconButton(onClick = { openDownloadsFolder(context) }) {
                    Icon(Icons.Default.FolderOpen, contentDescription = stringResource(R.string.open_downloads_folder))
                }
                if (completedDownloads.isNotEmpty()) {
                    IconButton(onClick = { deleteTargets = completedDownloads }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = stringResource(R.string.clear_completed))
                    }
                }
            },
        )

        AnimatedContent(
            targetState = selectionMode,
            label = "downloadsActionBar",
            modifier = Modifier.fillMaxWidth(),
        ) { selecting ->
            if (selecting) {
                DownloadSelectionBar(
                    selected = selected,
                    onClear = { selectedIds = emptySet() },
                    onRename = { renameTarget = selected.singleOrNull() },
                    onDelete = { deleteTargets = selected },
                    onDone = { selectedIds = emptySet() },
                )
            } else {
                NiraSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.search_downloads),
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        if (downloads.isEmpty() && allTorrents.isEmpty() && pendingTorrents.isEmpty()) {
            NiraEmptyState(
                title = stringResource(R.string.no_downloads_yet),
                icon = Icons.AutoMirrored.Filled.InsertDriveFile,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
            )
        } else {
            val activeTitle = stringResource(R.string.active_downloads, activeDownloads.size)
            val completedTitle = stringResource(R.string.completed_section, completedDownloads.size)
            val torrentsTitle = stringResource(R.string.torrents)
            val threadsTotal = activeThreadMap.values.sum()
            val threadsTitle = if (threadsTotal > 0) {
                activeTitle + " · " + stringResource(R.string.download_threads_total, threadsTotal)
            } else {
                activeTitle
            }
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                downloadSection(
                    key = "active",
                    title = threadsTitle,
                    downloads = activeDownloads,
                    selectedIds = selectedIds,
                    selectionMode = selectionMode,
                    onItemClick = { /* active items don't open */ },
                    onToggleSelection = toggleSelection,
                    onLongClick = startSelection,
                )
                if (torrents.isNotEmpty() || pendingTorrents.isNotEmpty()) {
                    item(key = "header-torrents") { NiraSectionHeader(title = torrentsTitle) }
                    itemsIndexed(pendingTorrents, key = { _, p -> "pending-${p.id}" }) { index, p ->
                        PendingTorrentRow(
                            item = p,
                            isTopRow = index == 0,
                            isBottomRow = index == pendingTorrents.lastIndex && torrents.isEmpty(),
                        )
                    }
                    itemsIndexed(torrents, key = { _, t -> "torrent-${t.hash}" }) { index, t ->
                        TorrentRow(
                            item = t,
                            isTopRow = index == 0 && pendingTorrents.isEmpty(),
                            isBottomRow = index == torrents.lastIndex,
                            onClick = { torrentDetails = t.hash },
                        )
                    }
                }
                downloadSection(
                    key = "completed",
                    title = completedTitle,
                    downloads = completedDownloads,
                    selectedIds = selectedIds,
                    selectionMode = selectionMode,
                    onItemClick = { dl -> onCompletedItemClick(context, dl) },
                    onToggleSelection = toggleSelection,
                    onLongClick = startSelection,
                )
            }
        }
    }

    val promptId by torrentEngine.prompt.collectAsState()
    pendingTorrents.firstOrNull { it.id == promptId && it.state == PendingState.READY }?.let { item ->
        TorrentAddDialog(item = item, onDismiss = { torrentEngine.showPrompt(null) })
    }

    torrentDetails?.let { hash ->
        TorrentDetailsDialog(hash = hash, onDismiss = { torrentDetails = null })
    }

    deleteTargets?.let { targets ->
        DeleteDownloadsDialog(
            downloads = targets,
            onDismiss = { deleteTargets = null },
            onConfirm = { deleteFiles ->
                targets.forEach { deleteDownload(context, it, deleteFiles) }
                deleteTargets = null
                selectedIds = emptySet()
            },
        )
    }

    renameTarget?.let { target ->
        RenameDownloadDialog(
            download = target,
            onDismiss = { renameTarget = null },
            onRenamed = {
                renameTarget = null
                selectedIds = emptySet()
            },
        )
    }
}

@Composable
private fun PendingTorrentRow(item: PendingTorrent, isTopRow: Boolean, isBottomRow: Boolean) {
    val context = LocalContext.current
    val engine = remember { TorrentEngine.getInstance(context) }
    NiraCardRow(
        title = item.name,
        titleOverflow = TextOverflow.MiddleEllipsis,
        isTopRow = isTopRow,
        isBottomRow = isBottomRow,
        showDivider = !isBottomRow,
        onClick = { if (item.state == PendingState.READY) engine.showPrompt(item.id) },
        minRowHeight = 56.dp,
        dividerIndent = 60.dp,
        leading = {
            Icon(
                painter = painterResource(if (item.isMagnet) R.drawable.ic_magnet else R.drawable.ic_torrent),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        subtitle = {
            if (item.state == PendingState.FETCHING) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
            }
            Text(
                text = stringResource(
                    when (item.state) {
                        PendingState.FETCHING -> R.string.torrent_fetching_metadata
                        PendingState.READY -> R.string.torrent_choose_files
                        PendingState.FAILED -> R.string.torrent_failed_metadata
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (item.state == PendingState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailing = {
            IconButton(onClick = { engine.discardPending(item.id) }) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun TorrentRow(
    item: TorrentItem,
    isTopRow: Boolean,
    isBottomRow: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val engine = remember { TorrentEngine.getInstance(context) }
    NiraCardRow(
        title = item.name,
        titleOverflow = TextOverflow.MiddleEllipsis,
        isTopRow = isTopRow,
        isBottomRow = isBottomRow,
        showDivider = !isBottomRow,
        onClick = onClick,
        minRowHeight = 56.dp,
        dividerIndent = 60.dp,
        leading = {
            Icon(
                painter = painterResource(if (item.fromMagnet) R.drawable.ic_magnet else R.drawable.ic_torrent),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        trailing = {
            val running = item.phase == TorrentPhase.DOWNLOADING || item.phase == TorrentPhase.SEEDING ||
                item.phase == TorrentPhase.METADATA || item.phase == TorrentPhase.CHECKING
            if (!item.released && item.phase != TorrentPhase.SAVING) {
                FilledTonalIconButton(
                    onClick = { if (running) engine.pause(item.hash) else engine.resume(item.hash) },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = if (running) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = stringResource(if (running) R.string.pause else R.string.resume),
                    )
                }
            } else if (item.released) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = stringResource(R.string.completed),
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
        subtitle = {
            if (item.phase != TorrentPhase.COMPLETE && item.phase != TorrentPhase.SEEDING && item.phase != TorrentPhase.SAVING) {
                Spacer(Modifier.height(8.dp))
                if (item.phase == TorrentPhase.METADATA || item.phase == TorrentPhase.CHECKING) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { item.progress }, modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(4.dp))
            }
            Text(
                text = TorrentFormat.summary(context, item),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

private fun onCompletedItemClick(context: Context, dl: DownloadState) {
    when (dl.status) {
        DownloadState.Status.COMPLETED -> openDownloadedFile(context, dl)
        DownloadState.Status.FAILED -> {
            DownloadController.start(context, dl)
            Toast.makeText(context, context.getString(R.string.retrying_download), Toast.LENGTH_SHORT).show()
        }
        DownloadState.Status.CANCELLED -> {
            context.components.store.dispatch(DownloadAction.RemoveDownloadAction(dl.id))
            val freshDownload = DownloadState(
                id = UUID.randomUUID().toString(),
                url = dl.url,
                fileName = dl.fileName,
                contentType = dl.contentType,
                contentLength = dl.contentLength,
                userAgent = dl.userAgent,
                referrerUrl = dl.referrerUrl,
                status = DownloadState.Status.INITIATED
            )
            context.components.store.dispatch(DownloadAction.AddDownloadAction(freshDownload))
            Toast.makeText(context, context.getString(R.string.download_requeued), Toast.LENGTH_SHORT).show()
        }
        else -> {}
    }
}

/** Contextual action bar that replaces the search field while downloads are selected. */
@Composable
private fun DownloadSelectionBar(
    selected: List<DownloadState>,
    onClear: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val shareable = selected.mapNotNull { shareUriFor(context, it) }
    val canRename = selected.size == 1 && selected.single().status == DownloadState.Status.COMPLETED

    NiraSelectionBar(onClear = onClear) {
        if (shareable.isNotEmpty()) {
            IconButton(onClick = {
                shareDownloads(context, shareable)
                onDone()
            }) {
                Icon(
                    painter = painterResource(R.drawable.ios_share_24),
                    contentDescription = stringResource(R.string.share),
                )
            }
        }
        IconButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(
                ClipData.newPlainText("Download URL", selected.joinToString("\n") { it.url }),
            )
            Toast.makeText(context, context.getString(R.string.link_copied), Toast.LENGTH_SHORT).show()
            onDone()
        }) {
            Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.copy_link))
        }
        if (canRename) {
            IconButton(onClick = onRename) {
                Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.rename_action))
            }
        }
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Default.Delete,
                contentDescription = stringResource(R.string.delete),
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Confirms removal; files are only deleted when the user opts in. */
@Composable
private fun DeleteDownloadsDialog(
    downloads: List<DownloadState>,
    onDismiss: () -> Unit,
    onConfirm: (deleteFiles: Boolean) -> Unit,
) {
    var deleteFiles by remember { mutableStateOf(false) }
    val count = downloads.size
    NiraAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.delete_downloads_title, count, count)) },
        text = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { deleteFiles = !deleteFiles },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = deleteFiles, onCheckedChange = { deleteFiles = it })
                Text(stringResource(R.string.delete_downloads_files))
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(deleteFiles) }) {
                Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RenameDownloadDialog(
    download: DownloadState,
    onDismiss: () -> Unit,
    onRenamed: () -> Unit,
) {
    val context = LocalContext.current
    var name by remember(download.id) { mutableStateOf(download.fileName ?: "") }

    NiraAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_file)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !name.contains('/'),
                onClick = {
                    val file = download.filePath.let { java.io.File(it) }
                    if (file != null) {
                        val renamed = java.io.File(file.parentFile, name.trim())
                        if (file.renameTo(renamed)) {
                            context.components.store.dispatch(
                                DownloadAction.UpdateDownloadAction(
                                    download.copy(fileName = renamed.name),
                                ),
                            )
                        }
                    }
                    onRenamed()
                },
            ) { Text(stringResource(R.string.rename_action)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}

private fun LazyListScope.downloadSection(
    key: String,
    title: String,
    downloads: List<DownloadState>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    onItemClick: (DownloadState) -> Unit,
    onToggleSelection: (DownloadState) -> Unit,
    onLongClick: (DownloadState) -> Unit,
) {
    if (downloads.isEmpty()) return
    item(key = "header-$key") { NiraSectionHeader(title = title) }
    itemsIndexed(downloads, key = { _, dl -> "$key-${dl.id}" }) { index, download ->
        DownloadListItem(
            download = download,
            isTopRow = index == 0,
            isBottomRow = index == downloads.lastIndex,
            selected = download.id in selectedIds,
            onClick = { if (selectionMode) onToggleSelection(download) else onItemClick(download) },
            onLongClick = { onLongClick(download) },
        )
    }
}

@Composable
private fun DownloadListItem(
    download: DownloadState,
    isTopRow: Boolean,
    isBottomRow: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val isActive = download.status in ACTIVE_STATUSES
    val fileName = download.fileName ?: urlToFileName(download.url)

    NiraCardRow(
        title = fileName,
        titleOverflow = TextOverflow.MiddleEllipsis,
        isTopRow = isTopRow,
        isBottomRow = isBottomRow,
        showDivider = !isBottomRow,
        selected = selected,
        onClick = onClick,
        onLongClick = onLongClick,
        minRowHeight = 56.dp,
        dividerIndent = 60.dp,
        leading = {
            when {
                selected -> Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = stringResource(R.string.selected),
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                isActive -> {
                    val paused = download.status == DownloadState.Status.PAUSED
                    FilledTonalIconButton(
                        onClick = {
                            if (paused) {
                                DownloadController.resume(context, download)
                            } else {
                                DownloadController.pause(context, download.id)
                            }
                        },
                        enabled = download.status != DownloadState.Status.INITIATED,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = if (paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = stringResource(if (paused) R.string.resume else R.string.pause),
                        )
                    }
                }
                else -> Icon(
                    imageVector = fileIconForMimeType(download.contentType),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        subtitle = {
            if (isActive) {
                ActiveDownloadProgress(download)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    download.contentLength?.takeIf { it > 0 }?.let { size ->
                        Text(
                            text = formatBytes(size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    if (download.status != DownloadState.Status.COMPLETED) {
                        StatusChip(status = download.status)
                    }
                }
            }
        },
        trailing = {
            when (download.status) {
                DownloadState.Status.COMPLETED -> Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = stringResource(R.string.completed),
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(20.dp),
                )
                DownloadState.Status.FAILED, DownloadState.Status.CANCELLED -> IconButton(onClick = onClick) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.retry),
                        tint = if (download.status == DownloadState.Status.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
                else -> IconButton(onClick = { DownloadController.cancel(context, download) }) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.cancel),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
    )
}

/** Full-width progress bar plus percentage, transferred size and live speed. */
@Composable
private fun ActiveDownloadProgress(download: DownloadState) {
    val total = download.contentLength?.takeIf { it > 0L }
    val copied = download.currentBytesCopied
    val paused = download.status == DownloadState.Status.PAUSED
    val starting = download.status == DownloadState.Status.INITIATED
    val fraction = total?.let { (copied.toFloat() / it).coerceIn(0f, 1f) }
    val speed = rememberDownloadSpeed(download)

    Spacer(Modifier.height(8.dp))
    if (fraction != null && !starting) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth(),
            color = if (paused) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    } else {
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
    Spacer(Modifier.height(4.dp))

    val left = buildList {
        if (starting) {
            add(stringResource(R.string.status_starting))
        } else {
            fraction?.let { add("${(it * 100).toInt()}%") }
            add(
                if (total != null) "${formatBytes(copied)} / ${formatBytes(total)}" else formatBytes(copied),
            )
        }
    }.joinToString(" · ")
    val threads = ParallelDownloadService.activeThreads.collectAsState().value[download.id]
    val threadText = threads?.let { stringResource(R.string.download_threads, it) }
    val right = when {
        paused -> stringResource(R.string.status_paused)
        speed > 0L -> {
            val remaining = total?.let { (it - copied).coerceAtLeast(0L) / speed }
            listOfNotNull(threadText, "${formatBytes(speed)}/s", remaining?.let { formatDuration(it) }).joinToString(" · ")
        }
        else -> null
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = left,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (right != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = right,
                style = MaterialTheme.typography.bodySmall,
                color = if (paused) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

internal fun formatDuration(seconds: Long): String = when {
    seconds >= 3600 -> "${seconds / 3600}h ${seconds % 3600 / 60}m left"
    seconds >= 60 -> "${seconds / 60}m ${seconds % 60}s left"
    else -> "${seconds}s left"
}

/** Bytes/second derived from successive progress updates, sampled at most twice a second. */
@Composable
private fun rememberDownloadSpeed(download: DownloadState): Long {
    var speed by remember(download.id) { mutableLongStateOf(0L) }
    var lastSample by remember(download.id) { mutableStateOf<Pair<Long, Long>?>(null) }
    val copied = download.currentBytesCopied
    val downloading = download.status == DownloadState.Status.DOWNLOADING

    LaunchedEffect(copied, downloading) {
        if (!downloading) {
            speed = 0L
            lastSample = null
            return@LaunchedEffect
        }
        val now = SystemClock.elapsedRealtime()
        val previous = lastSample
        if (previous == null) {
            lastSample = now to copied
        } else {
            val elapsed = now - previous.first
            if (elapsed >= 500L) {
                speed = ((copied - previous.second) * 1000L / elapsed).coerceAtLeast(0L)
                lastSample = now to copied
            }
        }
    }
    return speed
}

private fun openDownloadsFolder(context: Context) {
    try {
        context.startActivity(
            Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (e: Exception) {
        Toast.makeText(context, R.string.no_app_to_open_file, Toast.LENGTH_SHORT).show()
    }
}

private fun deleteDownload(context: Context, download: DownloadState, deleteFiles: Boolean) {
    if (download.status in ACTIVE_STATUSES) {
        DownloadController.cancel(context, download)
        return
    }
    context.components.store.dispatch(DownloadAction.RemoveDownloadAction(download.id))
    if (deleteFiles) {
        try { java.io.File(download.filePath).delete() } catch (e: Exception) { /* ignore */ }
    }
}

private fun shareUriFor(context: Context, download: DownloadState): Uri? {
    if (download.status != DownloadState.Status.COMPLETED) return null
    val file = download.filePath.let { java.io.File(it) }?.takeIf { it.exists() } ?: return null
    return try {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    } catch (e: IllegalArgumentException) {
        null
    }
}

private fun shareDownloads(context: Context, uris: List<Uri>) {
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uris.single())
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
    }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
fun StatusChip(status: DownloadState.Status) {
    val (labelRes, containerColor, contentColor) = when (status) {
        DownloadState.Status.DOWNLOADING -> Triple(
            R.string.status_downloading,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        DownloadState.Status.INITIATED -> Triple(
            R.string.status_starting,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        DownloadState.Status.FAILED -> Triple(
            R.string.status_failed,
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.error
        )
        DownloadState.Status.PAUSED -> Triple(
            R.string.status_paused,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
        DownloadState.Status.CANCELLED -> Triple(
            R.string.status_cancelled,
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
        else -> Triple(
            null,
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    AssistChip(
        onClick = {},
        label = {
            Text(
                text = labelRes?.let { stringResource(it) } ?: status.name,
                style = MaterialTheme.typography.labelSmall
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = containerColor,
            labelColor = contentColor
        ),
        border = null,
        modifier = Modifier.height(22.dp)
    )
}

// ── Helpers ──────────────────────────────────────────────────────────────────

private fun fileIconForMimeType(mimeType: String?): ImageVector {
    if (mimeType == null) return Icons.AutoMirrored.Filled.InsertDriveFile
    return when {
        mimeType.startsWith("image/") -> Icons.Default.Image
        mimeType.startsWith("video/") -> Icons.Default.VideoFile
        mimeType.startsWith("audio/") -> Icons.Default.AudioFile
        mimeType == "application/pdf" -> Icons.Default.PictureAsPdf
        mimeType.contains("zip") || mimeType.contains("archive") ||
                mimeType.contains("compressed") || mimeType.contains("tar") ||
                mimeType.contains("gzip") || mimeType.contains("7z") ||
                mimeType.contains("rar") -> Icons.Default.FolderZip
        else -> Icons.AutoMirrored.Filled.InsertDriveFile
    }
}

internal fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1_073_741_824L -> "%.1f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> "%.1f MB".format(bytes / 1_048_576.0)
        bytes >= 1_024L -> "%.0f KB".format(bytes / 1_024.0)
        else -> "$bytes B"
    }
}

private fun urlToFileName(url: String): String {
    return url.substringAfterLast('/').substringBefore('?').ifBlank { "download" }
}

private fun openDownloadedFile(context: android.content.Context, download: DownloadState) {
    context.components.downloadsUseCases.openAlreadyDownloadedFile(
        download.sessionId ?: "",
        download,
        download.filePath
    )
}
