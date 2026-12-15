@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.prirai.android.nira.settings.fragment

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.browser.profile.ProfileIcons
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.components.UserJsManager
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraSheetHeader
import com.prirai.android.nira.ui.components.NiraWindowDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface ImportState {
    data object Loading : ImportState
    data class Failed(val message: String) : ImportState
    data class Ready(val analysis: UserJsManager.Analysis) : ImportState
}

/**
 * Review window for an uploaded user.js: shows what it adds, lets the user resolve every
 * conflict (against the suggested prefs, or repeated keys inside the file) and picks the
 * profiles the result applies to.
 */
class UserJsImportDialogFragment : NiraWindowDialogFragment() {

    @Composable
    override fun WindowContent() {
        val context = LocalContext.current
        val uri = remember { Uri.parse(requireArguments().getString(ARG_URI)) }
        var state by remember { mutableStateOf<ImportState>(ImportState.Loading) }

        LaunchedEffect(uri) {
            state = withContext(Dispatchers.IO) {
                runCatching { UserJsManager.analyse(context, UserJsManager.readImport(context, uri)) }
                    .fold({ ImportState.Ready(it) }, { ImportState.Failed(it.message ?: "") })
            }
        }

        Column {
            NiraSheetHeader(
                title = stringResource(R.string.gecko_prefs_import_title),
                onClose = { dismiss() },
                showDragHandle = false,
            )
            when (val s = state) {
                ImportState.Loading -> CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(32.dp)
                )
                is ImportState.Failed -> {
                    Text(
                        text = stringResource(R.string.gecko_import_failed, s.message),
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = { dismiss() }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(stringResource(R.string.close))
                    }
                }
                is ImportState.Ready -> ReviewContent(s.analysis)
            }
        }
    }

    @Composable
    private fun ReviewContent(analysis: UserJsManager.Analysis) {
        val context = LocalContext.current
        val profiles = remember { ProfileManager.getInstance(context).getAllProfiles() }
        val selected = remember {
            mutableStateListOf(ProfileManager.getInstance(context).getActiveProfile().id)
        }
        val choices = remember { mutableStateMapOf<String, String>() }
        var showAdditions by remember { mutableStateOf(false) }
        val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.7f).dp

        Text(
            text = stringResource(
                R.string.gecko_import_summary,
                analysis.additions.size, analysis.conflicts.size, analysis.unchanged,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )

        LazyColumn(
            modifier = Modifier.heightIn(max = maxHeight),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { SectionTitle(stringResource(R.string.gecko_import_profiles)) }
            items(profiles.size, key = { "profile-${profiles[it].id}" }) { i ->
                val p = profiles[i]
                val checked = p.id in selected
                val toggle = { if (checked) selected.remove(p.id) else selected.add(p.id); Unit }
                NiraCardRow(
                    title = p.name,
                    isTopRow = i == 0,
                    isBottomRow = i == profiles.lastIndex,
                    showDivider = i != profiles.lastIndex,
                    onClick = toggle,
                    leading = {
                        Icon(
                            imageVector = ProfileIcons.iconFor(p.emoji),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    },
                    trailing = { Checkbox(checked = checked, onCheckedChange = { toggle() }) },
                )
            }

            if (analysis.conflicts.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.gecko_import_conflicts, analysis.conflicts.size)) }
                item {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        Text(
                            text = stringResource(
                                if (analysis.baseEnabled) R.string.gecko_import_conflicts_help
                                else R.string.gecko_import_conflicts_help_repeated
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (analysis.baseEnabled) {
                                TextButton(onClick = {
                                    analysis.conflicts.forEach { c -> c.suggested?.let { choices[c.key] = it } }
                                }) { Text(stringResource(R.string.gecko_import_keep_suggested_all)) }
                            }
                            TextButton(onClick = {
                                analysis.conflicts.forEach { c -> choices[c.key] = c.values.first() }
                            }) { Text(stringResource(R.string.gecko_import_use_mine_all)) }
                        }
                    }
                }
                items(analysis.conflicts, key = { "conflict-${it.key}" }) { c ->
                    ConflictCard(c, choices[c.key] ?: c.values.first()) { choices[c.key] = it }
                }
            }

            if (analysis.additions.isNotEmpty()) {
                item {
                    NiraCardRow(
                        title = stringResource(R.string.gecko_import_additions, analysis.additions.size),
                        isTopRow = true,
                        isBottomRow = !showAdditions,
                        showDivider = showAdditions,
                        onClick = { showAdditions = !showAdditions },
                        trailing = {
                            Text(
                                stringResource(if (showAdditions) R.string.gecko_import_hide else R.string.gecko_import_show),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        },
                    )
                }
                if (showAdditions) {
                    items(analysis.additions.size, key = { "add-${analysis.additions[it].first}" }) { i ->
                        val (k, v) = analysis.additions[i]
                        NiraCardRow(
                            title = k,
                            isTopRow = false,
                            isBottomRow = i == analysis.additions.lastIndex,
                            showDivider = i != analysis.additions.lastIndex,
                            subtitle = { MonoText(v) },
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { dismiss() }) { Text(stringResource(android.R.string.cancel)) }
            Button(
                enabled = selected.isNotEmpty(),
                onClick = {
                    val overlay = UserJsManager.buildOverlay(analysis, choices)
                    UserJsManager.saveOverlay(context, selected.toList(), overlay)
                    Toast.makeText(
                        context,
                        context.getString(R.string.gecko_import_saved, overlay.size, selected.size),
                        Toast.LENGTH_LONG,
                    ).show()
                    dismiss()
                },
            ) { Text(stringResource(R.string.gecko_import_apply)) }
        }
    }

    @Composable
    private fun ConflictCard(c: UserJsManager.Conflict, chosen: String, onChoose: (String) -> Unit) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(c.key, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    c.suggested?.let { s ->
                        FilterChip(
                            selected = chosen == s,
                            onClick = { onChoose(s) },
                            label = { Text(stringResource(R.string.gecko_import_suggested, s), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                    c.values.filter { it != c.suggested }.forEachIndexed { i, v ->
                        FilterChip(
                            selected = chosen == v,
                            onClick = { onChoose(v) },
                            label = {
                                Text(
                                    stringResource(
                                        if (c.values.size > 1 && i > 0) R.string.gecko_import_earlier else R.string.gecko_import_yours, v
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val ARG_URI = "uri"
        private const val TAG = "UserJsImport"

        fun show(fm: FragmentManager, uri: Uri) = showOnce(fm, TAG) {
            UserJsImportDialogFragment().apply { arguments = android.os.Bundle().apply { putString(ARG_URI, uri.toString()) } }
        }
    }
}

/** Lists the profiles that carry custom prefs and lets the user inspect or remove them. */
class UserJsManageDialogFragment : NiraWindowDialogFragment() {

    @Composable
    override fun WindowContent() {
        val context = LocalContext.current
        val profiles = remember { ProfileManager.getInstance(context).getAllProfiles() }
        var version by remember { mutableStateOf(0) }
        val withPrefs = remember(version) {
            profiles.map { it to UserJsManager.overlayFor(context, it.id) }.filter { it.second.isNotEmpty() }
        }
        var expanded by remember { mutableStateOf<String?>(null) }

        Column {
            NiraSheetHeader(
                title = stringResource(R.string.gecko_prefs_manage_title),
                onClose = { dismiss() },
                showDragHandle = false,
            )
            if (withPrefs.isEmpty()) {
                Text(
                    stringResource(R.string.gecko_manage_empty),
                    modifier = Modifier.padding(20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(
                modifier = Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.7f).dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                items(withPrefs.size, key = { "m-${withPrefs[it].first.id}" }) { i ->
                    val (p: BrowserProfile, prefs) = withPrefs[i]
                    Column {
                        NiraCardRow(
                            title = p.name,
                            isTopRow = i == 0,
                            isBottomRow = i == withPrefs.lastIndex && expanded != p.id,
                            showDivider = true,
                            onClick = { expanded = if (expanded == p.id) null else p.id },
                            leading = {
                                Icon(ProfileIcons.iconFor(p.emoji), null, tint = MaterialTheme.colorScheme.primary)
                            },
                            subtitle = { Text(stringResource(R.string.gecko_manage_count, prefs.size), style = MaterialTheme.typography.bodySmall) },
                            trailing = {
                                TextButton(onClick = {
                                    UserJsManager.removeOverlay(context, p.id)
                                    version++
                                    Toast.makeText(context, R.string.gecko_prefs_restart, Toast.LENGTH_LONG).show()
                                }) { Text(stringResource(R.string.gecko_manage_remove)) }
                            },
                        )
                        if (expanded == p.id) {
                            prefs.entries.forEachIndexed { j, (k, v) ->
                                NiraCardRow(
                                    title = k,
                                    isTopRow = false,
                                    isBottomRow = j == prefs.size - 1,
                                    showDivider = j != prefs.size - 1,
                                    subtitle = { MonoText(v) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "UserJsManage"
        fun show(fm: FragmentManager) = showOnce(fm, TAG) { UserJsManageDialogFragment() }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
}

@Composable
private fun MonoText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
