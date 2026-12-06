package com.prirai.android.nira.downloads

import android.app.Activity
import android.text.format.Formatter
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.preferences.UserPreferences
import com.prirai.android.nira.theme.ThemeManager
import com.prirai.android.nira.ui.components.NiraAlertDialog
import com.prirai.android.nira.ui.theme.NiraTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mozilla.components.browser.state.state.content.DownloadState
import mozilla.components.feature.downloads.CurrentDownloadState
import mozilla.components.feature.downloads.FileNameOfDuplicateIfAlreadyDownloaded
import mozilla.components.feature.downloads.NegativeActionCallback
import mozilla.components.feature.downloads.OpenFileCallback
import mozilla.components.feature.downloads.PositiveActionCallback

/** Nira's "Download file?" confirmation, shown through `DownloadsFeature.customFirstPartyDownloadDialog`. */
object NiraDownloadPrompt {

    fun show(
        activity: Activity?,
        state: CurrentDownloadState,
        duplicate: FileNameOfDuplicateIfAlreadyDownloaded,
        positive: PositiveActionCallback,
        negative: NegativeActionCallback,
        openFile: OpenFileCallback,
    ) {
        val host = activity?.window?.decorView as? ViewGroup ?: return
        val view = ComposeView(activity)
        val dismiss = { host.removeView(view) }
        view.setContent {
            val context = LocalContext.current
            val prefs = UserPreferences(context)
            NiraTheme(
                darkTheme = ThemeManager.isDarkMode(context),
                amoledMode = prefs.amoledMode,
                dynamicColor = prefs.dynamicColors,
                profileTint = false,
            ) {
                DownloadPromptContent(
                    download = state.value,
                    duplicateName = duplicate.value,
                    onDownload = { dismiss(); positive.value(it) },
                    onCancel = { dismiss(); negative.value() },
                    onOpenExisting = { dismiss(); openFile.value() },
                )
            }
        }
        host.addView(view, ViewGroup.LayoutParams(0, 0))
    }
}

@Composable
private fun DownloadPromptContent(
    download: DownloadState,
    duplicateName: String?,
    onDownload: (DownloadState) -> Unit,
    onCancel: () -> Unit,
    onOpenExisting: () -> Unit,
) {
    val context = LocalContext.current
    var resolved by remember { mutableStateOf(download) }
    LaunchedEffect(download.id) {
        resolved = withContext(Dispatchers.IO) { DownloadFileNamer.resolve(context, download) }
    }
    val size = resolved.contentLength?.takeIf { it > 0 }?.let { Formatter.formatFileSize(context, it) }
    val source = runCatching { java.net.URI(download.url).host }.getOrNull()?.removePrefix("www.")
        ?: download.url.substringBefore(':')

    NiraAlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.download_prompt_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = resolved.fileName.orEmpty(),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(size, source).joinToString(" · "),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (duplicateName != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.download_prompt_duplicate, duplicateName),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDownload(resolved) }) { Text(stringResource(R.string.download_prompt_download)) }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            if (duplicateName != null) {
                TextButton(onClick = onOpenExisting) { Text(stringResource(R.string.open)) }
            }
        },
    )
}
