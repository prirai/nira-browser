@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.prirai.android.nira.torrent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.ui.components.NiraAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mozilla.components.concept.fetch.Request

/** A magnet link or .torrent (url, or already-read bytes) to add. */
class TorrentRequest(val source: String, val bytes: ByteArray? = null)

object TorrentRequests {
    const val EXTRA_OPEN_DOWNLOADS = "com.prirai.android.nira.OPEN_DOWNLOADS"

    /** Lists the torrent in the Downloads window right away and brings the browser forward. */
    fun open(context: Context, request: TorrentRequest) {
        TorrentEngine.getInstance(context).enqueue(request.source, request.bytes)
        context.startActivity(
            Intent(context, BrowserActivity::class.java)
                .putExtra(EXTRA_OPEN_DOWNLOADS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }
}

/** Receives magnet links and .torrent files from other apps and hands them to the Downloads window. */
class TorrentAddActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent?.data
        if (data == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            val request = withContext(Dispatchers.IO) {
                if (data.scheme.equals("magnet", ignoreCase = true)) {
                    TorrentRequest(data.toString())
                } else {
                    runCatching { contentResolver.openInputStream(data)?.use { it.readBytes() } }
                        .getOrNull()?.let { TorrentRequest(data.toString(), it) }
                }
            }
            request?.let { TorrentRequests.open(this@TorrentAddActivity, it) }
            finish()
        }
    }

    companion object {
        fun launch(context: Context, source: String) = TorrentRequests.open(context, TorrentRequest(source))
    }
}

/** File selection and sequential mode for a torrent whose metadata has been fetched. */
@Composable
fun TorrentAddDialog(item: PendingTorrent, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val engine = remember { TorrentEngine.getInstance(context) }
    val preview = item.preview ?: return
    var sequential by remember { mutableStateOf(false) }
    val files = remember(preview) { preview.files }
    val checked = remember(preview) { files.map { true }.toMutableStateList() }

    NiraAlertDialog(
        onDismissRequest = onDismiss,
        icon = { androidx.compose.material3.Icon(painterResource(if (item.isMagnet) R.drawable.ic_magnet else R.drawable.ic_torrent), null) },
        title = { Text(preview.name, maxLines = 2, overflow = TextOverflow.MiddleEllipsis) },
        text = {
            Column {
                Text(
                    TorrentFormat.size(context, preview.totalSize),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ToggleRow(stringResource(R.string.torrent_sequential), sequential) { sequential = it }
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    itemsIndexed(files, key = { i, _ -> i }) { i, (path, size) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = checked[i], onCheckedChange = { checked[i] = it })
                            Column(Modifier.weight(1f)) {
                                Text(path, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    TorrentFormat.size(context, size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = checked.any { it },
                onClick = { engine.confirmPending(item.id, checked.toList(), sequential) },
            ) { Text(stringResource(R.string.torrent_download)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.later)) } },
    )
}

/** Live details and controls for one torrent: stats, reannounce, sequential, seeding, file selection. */
@Composable
fun TorrentDetailsDialog(hash: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val engine = remember { TorrentEngine.getInstance(context) }
    val items by engine.items.collectAsState()
    val item = items.firstOrNull { it.hash == hash }
    var files by remember { mutableStateOf(emptyList<TorrentFileEntry>()) }
    LaunchedEffect(hash, items) { files = engine.files(hash) }

    if (item == null) {
        onDismiss()
        return
    }

    NiraAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.name, maxLines = 2, overflow = TextOverflow.MiddleEllipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    TorrentFormat.summary(context, item),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    TorrentFormat.size(context, item.totalDone) + " / " + TorrentFormat.size(context, item.totalWanted) +
                        " · " + stringResource(R.string.torrent_uploaded, TorrentFormat.size(context, item.uploaded)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ToggleRow(stringResource(R.string.torrent_sequential), item.sequential) { engine.setSequential(hash, it) }
                if (!item.released) {
                    ToggleRow(
                        stringResource(R.string.torrent_seed_toggle),
                        item.seedChoice == SeedChoice.SEED,
                    ) { if (it) engine.startSeeding(hash) else engine.stopSeeding(hash) }
                }
                Text(stringResource(R.string.torrent_files), style = MaterialTheme.typography.titleSmall)
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    itemsIndexed(files, key = { _, f -> f.index }) { _, f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = f.wanted, onCheckedChange = { engine.setFileWanted(hash, f.index, it) })
                            Column(Modifier.weight(1f)) {
                                Text(f.path, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    TorrentFormat.size(context, f.done) + " / " + TorrentFormat.size(context, f.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!item.released) {
                        TextButton(onClick = { engine.reannounce(hash) }) { Text(stringResource(R.string.torrent_reannounce)) }
                    }
                    TextButton(onClick = { engine.remove(hash, false); onDismiss() }) { Text(stringResource(R.string.torrent_remove)) }
                }
                TextButton(onClick = { engine.remove(hash, true); onDismiss() }) {
                    Text(stringResource(R.string.torrent_remove_with_data), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
