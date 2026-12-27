package com.prirai.android.nira.storage

import android.content.Context
import android.os.Bundle
import android.text.format.Formatter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.backup.ResetItem
import com.prirai.android.nira.backup.ResetManager
import com.prirai.android.nira.ext.enableEdgeToEdgeMode
import com.prirai.android.nira.preferences.UserPreferences
import com.prirai.android.nira.theme.ThemeManager
import com.prirai.android.nira.torrent.TorrentEngine
import com.prirai.android.nira.ui.components.NiraAlertDialog
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraSectionHeader
import com.prirai.android.nira.ui.components.NiraSheetHeader
import com.prirai.android.nira.ui.theme.NiraTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Chrome-style storage manager. It is declared as the app's `manageSpaceActivity`, so Android's
 * App info > Storage > "Manage space" / "Clear data" opens it instead of wiping everything.
 */
class StorageManagerActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdgeMode()
        setContentView(
            ComposeView(this).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    val prefs = UserPreferences(context)
                    NiraTheme(
                        darkTheme = ThemeManager.isDarkMode(context),
                        amoledMode = prefs.amoledMode,
                        dynamicColor = prefs.dynamicColors,
                    ) {
                        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                            StorageManagerScreen(onClose = { finish() })
                        }
                    }
                }
            },
        )
    }
}

private enum class StorageAction(
    val titleRes: Int,
    val summaryRes: Int,
) {
    CACHE(R.string.storage_cache, R.string.storage_cache_summary),
    TORRENT_DATA(R.string.storage_torrent_data, R.string.storage_torrent_data_summary),
    SITE_DATA(R.string.storage_site_data, R.string.storage_site_data_summary),
    HISTORY(R.string.storage_history, R.string.storage_history_summary),
    PERMISSIONS(R.string.storage_permissions, R.string.storage_permissions_summary),
    BOOKMARKS(R.string.ie_reset_bookmarks, R.string.storage_bookmarks_summary),
    WEB_APPS(R.string.ie_reset_webapps, R.string.storage_webapps_summary),
    PROFILES(R.string.ie_reset_profiles, R.string.storage_profiles_summary),
    SETTINGS(R.string.ie_reset_settings, R.string.storage_settings_summary),
    ALL(R.string.storage_clear_all, R.string.storage_clear_all_summary),
}

private data class StorageSizes(val total: Long, val cache: Long, val torrent: Long)

@Composable
private fun StorageManagerScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sizes by remember { mutableStateOf<StorageSizes?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<StorageAction?>(null) }

    LaunchedEffect(refresh) { sizes = withContext(Dispatchers.IO) { measure(context) } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState()),
    ) {
        NiraSheetHeader(
            title = stringResource(R.string.storage_manager_title),
            subtitle = sizes?.let { stringResource(R.string.storage_used, Formatter.formatFileSize(context, it.total)) },
            onClose = onClose,
            showDragHandle = false,
        )

        val groups = listOf(
            R.string.storage_section_browsing to listOf(
                StorageAction.CACHE to sizes?.cache,
                StorageAction.SITE_DATA to null,
                StorageAction.HISTORY to null,
                StorageAction.PERMISSIONS to null,
            ),
            R.string.storage_section_downloads to listOf(StorageAction.TORRENT_DATA to sizes?.torrent),
            R.string.storage_section_personal to listOf(
                StorageAction.BOOKMARKS to null,
                StorageAction.WEB_APPS to null,
                StorageAction.PROFILES to null,
                StorageAction.SETTINGS to null,
            ),
        )
        groups.forEach { (title, rows) ->
            NiraSectionHeader(title = stringResource(title))
            rows.forEachIndexed { index, (action, size) ->
                ActionRow(action, size, index == 0, index == rows.lastIndex) { pending = action }
            }
        }
        NiraSectionHeader(title = stringResource(R.string.storage_section_everything))
        ActionRow(StorageAction.ALL, null, isTop = true, isBottom = true) { pending = StorageAction.ALL }
    }

    pending?.let { action ->
        NiraAlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(action.titleRes)) },
            text = { Text(stringResource(action.summaryRes)) },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    scope.launch {
                        val recreate = runAction(context, action)
                        refresh++
                        Toast.makeText(context, R.string.storage_cleared, Toast.LENGTH_SHORT).show()
                        if (recreate) (context as? android.app.Activity)?.recreate()
                    }
                }) { Text(stringResource(R.string.storage_clear), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun ActionRow(
    action: StorageAction,
    size: Long?,
    isTop: Boolean,
    isBottom: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    NiraCardRow(
        title = stringResource(action.titleRes),
        isTopRow = isTop,
        isBottomRow = isBottom,
        showDivider = !isBottom,
        minRowHeight = 64.dp,
        dividerIndent = 16.dp,
        onClick = onClick,
        subtitle = {
            Text(
                text = stringResource(action.summaryRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailing = {
            if (size != null) {
                Text(
                    text = Formatter.formatFileSize(context, size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        },
    )
}

/** Runs [action]; returns true when the UI should be recreated to pick up reset settings. */
private suspend fun runAction(context: Context, action: StorageAction): Boolean {
    when (action) {
        StorageAction.CACHE -> {
            ResetManager.reset(context, setOf(ResetItem.CACHE))
            withContext(Dispatchers.IO) { context.cacheDir.listFiles()?.forEach { it.deleteRecursively() } }
        }
        StorageAction.TORRENT_DATA -> TorrentEngine.getInstance(context).clearUnusedData()
        StorageAction.SITE_DATA -> ResetManager.reset(context, setOf(ResetItem.COOKIES))
        StorageAction.HISTORY -> ResetManager.reset(context, setOf(ResetItem.HISTORY))
        StorageAction.PERMISSIONS -> ResetManager.reset(context, setOf(ResetItem.PERMISSIONS))
        StorageAction.BOOKMARKS -> ResetManager.reset(context, setOf(ResetItem.BOOKMARKS))
        StorageAction.WEB_APPS -> ResetManager.reset(context, setOf(ResetItem.WEB_APPS))
        StorageAction.PROFILES -> ResetManager.reset(context, setOf(ResetItem.PROFILES))
        StorageAction.SETTINGS -> return ResetManager.reset(context, setOf(ResetItem.SETTINGS))
        StorageAction.ALL -> {
            runAction(context, StorageAction.CACHE)
            runAction(context, StorageAction.TORRENT_DATA)
            ResetManager.reset(context, setOf(ResetItem.COOKIES, ResetItem.HISTORY, ResetItem.PERMISSIONS))
        }
    }
    return false
}

private fun measure(context: Context): StorageSizes {
    fun size(file: File?): Long = file?.walkTopDown()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    val cache = size(context.cacheDir) + size(context.codeCacheDir)
    val torrent = size(File(context.filesDir, "torrent-data"))
    val total = size(context.filesDir) + cache + size(File(context.applicationInfo.dataDir, "databases")) +
        size(File(context.applicationInfo.dataDir, "shared_prefs"))
    return StorageSizes(total = total, cache = cache, torrent = torrent)
}
