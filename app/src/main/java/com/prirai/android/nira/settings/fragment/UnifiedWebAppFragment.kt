@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.prirai.android.nira.settings.fragment

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.TextButton
import com.prirai.android.nira.webapp.WebAppEditDialog
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import androidx.lifecycle.Observer
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.preferences.UserPreferences
import com.prirai.android.nira.theme.ThemeManager
import com.prirai.android.nira.ui.components.NiraAlertDialog
import com.prirai.android.nira.ui.components.NiraSelectionBar
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraEmptyState
import com.prirai.android.nira.ui.components.NiraSearchField
import com.prirai.android.nira.ui.components.animateNiraGridItem
import com.prirai.android.nira.ui.components.animateNiraListItem
import com.prirai.android.nira.ui.components.pressScale
import com.prirai.android.nira.ui.theme.NiraTheme
import com.prirai.android.nira.utils.FaviconLoader
import com.prirai.android.nira.webapp.PwaIconFetcher
import com.prirai.android.nira.webapp.PwaSuggestionManager
import com.prirai.android.nira.webapp.WebAppActivity
import com.prirai.android.nira.webapp.WebAppClearDataDialog
import com.prirai.android.nira.webapp.WebAppCloneDialog
import com.prirai.android.nira.webapp.WebAppEntity
import com.prirai.android.nira.webapp.WebAppInstallDialogContent
import com.prirai.android.nira.webapp.WebAppUninstallDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


/**
 * Unified fragment for managing installed PWAs and discovering new ones,
 * on the shared Material 3 Expressive stack: an M3 [TabRow] switching
 * between the installed-apps list (grouped [NiraCardRow] rows with an
 * enable switch and a per-row action menu) and the PWA suggestion grid.
 */
class UnifiedWebAppFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = requireContext()
        return ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val prefs = UserPreferences(context)
                NiraTheme(
                    darkTheme = ThemeManager.isDarkMode(context),
                    amoledMode = prefs.amoledMode,
                    dynamicColor = prefs.dynamicColors,
                    profileTint = false,
                ) {
                    WebAppsScreen()
                }
            }
        }
    }

    companion object {
        fun newInstance(): UnifiedWebAppFragment {
            return UnifiedWebAppFragment()
        }
    }
}

/** An acknowledged message dialog: title, body and an optional labelled confirm action. */
private data class MessageDialog(
    val title: String,
    val message: String,
    val confirmText: String? = null,
    val onConfirm: (() -> Unit)? = null,
)

@Composable
private fun WebAppsScreen() {
    val context = LocalContext.current
    val components = context.components
    val scope = rememberCoroutineScope()
    val suggestionManager = remember { components.pwaSuggestionManager }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val installedApps by components.webAppManager.getAllWebApps().collectAsState(initial = emptyList())
    var suggestions by remember {
        mutableStateOf<List<PwaSuggestionManager.PwaSuggestion>>(emptyList())
    }

    DisposableEffect(suggestionManager) {
        val observer = Observer<List<PwaSuggestionManager.PwaSuggestion>> { suggestions = it }
        suggestionManager.suggestedPwas.observeForever(observer)
        onDispose { suggestionManager.suggestedPwas.removeObserver(observer) }
    }
    var refreshing by remember { mutableStateOf(false) }
    fun refreshInstalled() {
        if (refreshing) return
        refreshing = true
        scope.launch {
            com.prirai.android.nira.webapp.WebAppIconRefresher.refreshAll(context)
            refreshing = false
        }
    }
    var importProgress by remember { mutableStateOf<PwaSuggestionManager.ImportProgress?>(null) }
    var importReport by remember { mutableStateOf<PwaSuggestionManager.ImportReport?>(null) }
    DisposableEffect(suggestionManager) {
        val progressObserver = Observer<PwaSuggestionManager.ImportProgress?> { importProgress = it }
        val reportObserver = Observer<PwaSuggestionManager.ImportReport?> { importReport = it }
        suggestionManager.importProgress.observeForever(progressObserver)
        suggestionManager.importReport.observeForever(reportObserver)
        onDispose {
            suggestionManager.importProgress.removeObserver(progressObserver)
            suggestionManager.importReport.removeObserver(reportObserver)
        }
    }
    LaunchedEffect(suggestionManager) { suggestionManager.getAllSuggestedPwas() }

    val importPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                }
                if (text != null) suggestionManager.importUrls(text)
                else Toast.makeText(context, "Couldn't read that file", Toast.LENGTH_LONG).show()
            }
        }
    }

    var installTarget by remember { mutableStateOf<PwaSuggestionManager.PwaSuggestion?>(null) }
    var cloneTarget by remember { mutableStateOf<WebAppEntity?>(null) }
    var uninstallTargets by remember { mutableStateOf<List<WebAppEntity>>(emptyList()) }
    var clearDataTargets by remember { mutableStateOf<List<WebAppEntity>>(emptyList()) }
    var editTarget by remember { mutableStateOf<WebAppEntity?>(null) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    val selectedApps = installedApps.filter { it.id in selectedIds }
    var message by remember { mutableStateOf<MessageDialog?>(null) }

    fun showMessage(
        title: String,
        messageText: String,
        confirmText: String? = null,
        onConfirm: (() -> Unit)? = null,
    ) {
        message = MessageDialog(title, messageText, confirmText, onConfirm)
    }

    fun launchWebApp(webApp: WebAppEntity) {
        scope.launch {
            components.webAppManager.updateWebAppUsage(webApp.id)
            val intent = Intent(context, WebAppActivity::class.java).apply {
                putExtra(WebAppActivity.EXTRA_WEB_APP_URL, webApp.url)
            }
            context.startActivity(intent)
        }
    }

    fun launchSuggestedPwa(pwa: PwaSuggestionManager.PwaSuggestion) {
        context.startActivity(
            Intent(context, WebAppActivity::class.java).apply {
                putExtra(WebAppActivity.EXTRA_WEB_APP_URL, pwa.url)
            },
        )
    }

    fun addShortcut(webApp: WebAppEntity) {
        scope.launch {
            try {
                val icon = withContext(Dispatchers.IO) {
                    components.webAppManager.loadIconFromFile(webApp.iconUrl)
                        ?: FaviconLoader.loadFavicon(context, webApp.url)
                }
                val shortcut = ShortcutInfoCompat.Builder(context, "webapp_${webApp.id}")
                    .setShortLabel(webApp.name)
                    .setLongLabel(webApp.name)
                    .setIntent(
                        Intent(context, WebAppActivity::class.java).apply {
                            action = Intent.ACTION_VIEW
                            data = webApp.url.toUri()
                            putExtra(WebAppActivity.EXTRA_WEB_APP_URL, webApp.url)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                                Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        },
                    )
                    .apply {
                        setIcon(
                            if (icon != null) {
                                IconCompat.createWithBitmap(icon)
                            } else {
                                IconCompat.createWithResource(context, R.drawable.ic_language)
                            },
                        )
                    }
                    .build()

                // The system pins the shortcut on the user's confirmation.
                ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
            } catch (e: Exception) {
                showMessage(
                    context.getString(R.string.shortcut_failed),
                    e.message ?: context.getString(R.string.unknown_error),
                )
            }
        }
    }

    fun startInstallation(pwa: PwaSuggestionManager.PwaSuggestion, profileId: String) {
        installTarget = null
        scope.launch {
            try {
                // Check if already installed with same profile
                if (components.webAppManager.webAppExists(pwa.url, profileId)) {
                    showMessage(
                        context.getString(R.string.already_installed),
                        context.getString(R.string.web_app_already_installed_profile),
                    )
                    return@launch
                }

                val icon: Bitmap? = withContext(Dispatchers.IO) {
                    runCatching {
                        pwa.iconUrl?.let { PwaIconFetcher.load(it) }
                            ?: PwaIconFetcher.discover(pwa.url)
                            ?: FaviconLoader.loadFaviconForPwa(context, pwa.url, size = 128)
                    }.getOrNull()
                }

                components.webAppManager.installWebApp(
                    url = pwa.url,
                    name = pwa.name,
                    manifestUrl = null,
                    icon = icon,
                    themeColor = null,
                    backgroundColor = null,
                    profileId = profileId,
                )

                val intent = Intent(context, WebAppActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    data = pwa.url.toUri()
                    putExtra(WebAppActivity.EXTRA_WEB_APP_URL, pwa.url)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                        Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                }

                val shortcut = ShortcutInfoCompat.Builder(context, pwa.url)
                    .setShortLabel(pwa.name)
                    .setLongLabel(pwa.name)
                    .setIntent(intent)
                    .apply {
                        setIcon(
                            if (icon != null) {
                                IconCompat.createWithBitmap(icon)
                            } else {
                                IconCompat.createWithResource(context, R.drawable.ic_language)
                            },
                        )
                    }
                    .build()

                ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)

                showMessage(
                    context.getString(R.string.app_installed),
                    context.getString(R.string.pwa_installation_complete, pwa.name),
                    confirmText = context.getString(R.string.launch),
                    onConfirm = { launchSuggestedPwa(pwa) },
                )

                // Switch to the installed-apps tab, as before.
                selectedTab = 0
            } catch (e: Exception) {
                showMessage(
                    context.getString(R.string.installation_failed),
                    e.message ?: context.getString(R.string.unknown_error),
                )
            }
        }
    }

    fun cloneWebApp(webApp: WebAppEntity, newName: String, profileId: String) {
        cloneTarget = null
        scope.launch {
            try {
                val webAppManager = components.webAppManager
                webAppManager.installWebApp(
                    url = webApp.url,
                    name = newName,
                    manifestUrl = webApp.manifestUrl,
                    icon = webAppManager.loadIconFromFile(webApp.iconUrl),
                    themeColor = webApp.themeColor,
                    backgroundColor = webApp.backgroundColor,
                    profileId = profileId,
                    appType = webApp.appType,
                )
                showMessage(
                    context.getString(R.string.success),
                    context.getString(R.string.web_app_cloned_success, newName),
                )
            } catch (e: Exception) {
                showMessage(
                    context.getString(R.string.error),
                    e.message ?: context.getString(R.string.unknown_error),
                )
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (selectedApps.isNotEmpty() && selectedTab == 0) {
            val single = selectedApps.size == 1
            NiraSelectionBar(onClear = { selectedIds = emptySet() }) {
                if (single) {
                    IconButton(onClick = { editTarget = selectedApps.single() }) {
                        Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.edit_web_app))
                    }
                    IconButton(onClick = {
                        addShortcut(selectedApps.single())
                        selectedIds = emptySet()
                    }) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_shortcut))
                    }
                }
                IconButton(onClick = {
                    if (single) {
                        cloneTarget = selectedApps.single()
                    } else {
                        selectedApps.forEach {
                            cloneWebApp(it, context.getString(R.string.webapp_clone_name_suffix, it.name), it.profileId)
                        }
                        selectedIds = emptySet()
                    }
                }) {
                    Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.clone_webapp))
                }
            }
        }
        PrimaryTabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text(stringResource(R.string.installed_apps)) },
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text(stringResource(R.string.discover_apps)) },
            )
        }

        val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        AnimatedContent(
            targetState = selectedTab,
            transitionSpec = {
                fadeIn(animationSpec = effectsSpec) togetherWith fadeOut(animationSpec = effectsSpec)
            },
            label = "webapps-tab",
            modifier = Modifier.weight(1f),
        ) { tab ->
            when (tab) {
                0 -> InstalledAppsPane(
                    installedApps = installedApps,
                    refreshing = refreshing,
                    onRefresh = { refreshInstalled() },
                    selectedIds = selectedIds,
                    onLaunch = { launchWebApp(it) },
                    onToggleSelection = {
                        selectedIds = if (it.id in selectedIds) selectedIds - it.id else selectedIds + it.id
                    },
                )
                else -> DiscoverPane(
                    suggestions = suggestions,
                    progress = importProgress,
                    onImport = { importPicker.launch(arrayOf("text/*")) },
                    onInstall = { installTarget = it },
                )
            }
        }
    }

    installTarget?.let { pwa ->
        WebAppInstallDialogContent(
            appName = pwa.name,
            appUrl = pwa.url,
            appDescription = pwa.description,
            defaultProfileId = ProfileManager.getInstance(context).getActiveProfile().id,
            onDismiss = { installTarget = null },
            onInstall = { startInstallation(pwa, it) },
        )
    }

    cloneTarget?.let { webApp ->
        WebAppCloneDialog(
            webApp = webApp,
            onDismiss = { cloneTarget = null },
            onClone = { name, profileId -> cloneWebApp(webApp, name, profileId) },
        )
    }

    editTarget?.let { webApp ->
        WebAppEditDialog(
            webApp = webApp,
            onDismiss = { editTarget = null },
            onSave = { name, profileId ->
                editTarget = null
                selectedIds = emptySet()
                scope.launch {
                    components.webAppManager.updateWebApp(webApp.copy(name = name, profileId = profileId))
                }
            },
            onClearData = {
                editTarget = null
                clearDataTargets = listOf(webApp)
            },
            onUninstall = {
                editTarget = null
                uninstallTargets = listOf(webApp)
            },
        )
    }

    if (uninstallTargets.size == 1) {
        val webApp = uninstallTargets.single()
        WebAppUninstallDialog(
            webApp = webApp,
            onDismiss = { uninstallTargets = emptyList() },
            onConfirm = {
                uninstallTargets = emptyList()
                selectedIds = emptySet()
                scope.launch { components.webAppManager.uninstallWebApp(webApp.id) }
            },
        )
    } else if (uninstallTargets.size > 1) {
        val apps = uninstallTargets
        NiraAlertDialog(
            onDismissRequest = { uninstallTargets = emptyList() },
            title = {
                Text(
                    text = stringResource(R.string.uninstall_apps_title, apps.size),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                )
            },
            text = { Text(apps.joinToString(", ") { it.name }) },
            confirmButton = {
                Button(
                    onClick = {
                        uninstallTargets = emptyList()
                        selectedIds = emptySet()
                        scope.launch { apps.forEach { components.webAppManager.uninstallWebApp(it.id) } }
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.uninstall)) }
            },
            dismissButton = {
                TextButton(onClick = { uninstallTargets = emptyList() }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (clearDataTargets.size == 1) {
        val webApp = clearDataTargets.single()
        WebAppClearDataDialog(
            webApp = webApp,
            onDismiss = { clearDataTargets = emptyList() },
            onConfirm = {
                clearDataTargets = emptyList()
                selectedIds = emptySet()
                components.webAppManager.clearSiteData(webApp)
                Toast.makeText(
                    context,
                    context.getString(R.string.web_app_data_cleared, webApp.name),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    } else if (clearDataTargets.size > 1) {
        val apps = clearDataTargets
        NiraAlertDialog(
            onDismissRequest = { clearDataTargets = emptyList() },
            title = {
                Text(
                    text = stringResource(R.string.clear_data_apps_title, apps.size),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                )
            },
            text = { Text(apps.joinToString(", ") { it.name }) },
            confirmButton = {
                Button(
                    onClick = {
                        clearDataTargets = emptyList()
                        selectedIds = emptySet()
                        apps.forEach { components.webAppManager.clearSiteData(it) }
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.clear_data)) }
            },
            dismissButton = {
                TextButton(onClick = { clearDataTargets = emptyList() }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    importReport?.let { report ->
        NiraAlertDialog(
            onDismissRequest = { suggestionManager.consumeImportReport() },
            title = {
                Text(
                    text = "Import finished",
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                )
            },
            text = {
                Text(
                    "Added ${report.added}, already in Discover ${report.existing}, " +
                        "skipped ${report.rejected}.\n\nSave the report to Downloads?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        suggestionManager.consumeImportReport()
                        scope.launch {
                            val file = withContext(Dispatchers.IO) { suggestionManager.saveReportToDownloads(report) }
                            Toast.makeText(
                                context,
                                if (file != null) "Saved $file to Downloads" else "Couldn't save the report",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(android.R.string.yes)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { suggestionManager.consumeImportReport() }) {
                    Text(stringResource(android.R.string.no))
                }
            },
        )
    }

    message?.let { msg ->
        NiraAlertDialog(
            onDismissRequest = { message = null },
            title = {
                Text(
                    text = msg.title,
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                )
            },
            text = { Text(msg.message) },
            confirmButton = {
                Button(
                    onClick = {
                        message = null
                        msg.onConfirm?.invoke()
                    },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(msg.confirmText ?: stringResource(android.R.string.ok))
                }
            },
        )
    }
}

/** The Installed tab: PWAs and custom apps as two grouped [NiraCardRow] sections; long-press selects. */
@Composable
private fun InstalledAppsPane(
    installedApps: List<WebAppEntity>,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    selectedIds: Set<String>,
    onLaunch: (WebAppEntity) -> Unit,
    onToggleSelection: (WebAppEntity) -> Unit,
) {
    if (installedApps.isEmpty()) {
        NiraEmptyState(
            title = stringResource(R.string.no_installed_webapps),
            icon = Icons.Rounded.Apps,
        )
        return
    }

    val sections = listOf(
        stringResource(R.string.webapps_section_pwas) to
            installedApps.filter { it.appType != WebAppEntity.TYPE_CUSTOM },
        stringResource(R.string.webapps_section_custom) to
            installedApps.filter { it.appType == WebAppEntity.TYPE_CUSTOM },
    ).filter { it.second.isNotEmpty() }
    val selectionMode = selectedIds.isNotEmpty()

    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
    ) {
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
            sections.forEach { (title, apps) ->
                item(key = "header-$title") {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 24.dp, top = 12.dp, bottom = 8.dp),
                    )
                }
                itemsIndexed(items = apps, key = { _, webApp -> "webapp-${webApp.id}" }) { index, webApp ->
                    NiraCardRow(
                        title = webApp.name,
                        isTopRow = index == 0,
                        isBottomRow = index == apps.lastIndex,
                        showDivider = index != apps.lastIndex,
                        selected = webApp.id in selectedIds,
                        onClick = { if (selectionMode) onToggleSelection(webApp) else onLaunch(webApp) },
                        onLongClick = { onToggleSelection(webApp) },
                        modifier = Modifier.then(animateNiraListItem()),
                        leading = { InstalledWebAppFavicon(webApp = webApp) },
                    )
                }
            }
        }
    }
}

/**
 * The Discover tab: the web app list filtered by category chips, with a button that imports
 * a text file of URLs and keeps the ones that pass the installability check.
 */
@Composable
private fun DiscoverPane(
    suggestions: List<PwaSuggestionManager.PwaSuggestion>,
    progress: PwaSuggestionManager.ImportProgress?,
    onImport: () -> Unit,
    onInstall: (PwaSuggestionManager.PwaSuggestion) -> Unit,
) {
    if (suggestions.isEmpty()) {
        NiraEmptyState(
            title = stringResource(R.string.no_suggested_webapps),
            icon = Icons.Rounded.TravelExplore,
        )
        return
    }

    var category by rememberSaveable { mutableStateOf<String?>(null) }
    val categories = suggestions.groupingBy { it.category }.eachCount()
        .entries.sortedWith(compareBy({ it.key == PwaSuggestionManager.CATEGORY_OTHER }, { it.key }))
    val activeCategory = category?.takeIf { c -> categories.any { it.key == c } }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(suggestions, activeCategory, query) {
        val inCategory = suggestions.filter { activeCategory == null || it.category == activeCategory }
        if (query.isBlank()) {
            inCategory.sortedBy { it.name.lowercase() }
        } else {
            inCategory.mapNotNull { pwa -> fuzzyScore(pwa, query)?.let { pwa to it } }
                .sortedWith(compareBy({ it.second }, { it.first.name.lowercase() }))
                .map { it.first }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        NiraSearchField(
            query = query,
            onQueryChange = { query = it },
            placeholder = stringResource(R.string.webapps_search_hint),
            onClear = { query = "" },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
        )
        androidx.compose.foundation.lazy.LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                androidx.compose.material3.FilterChip(
                    selected = activeCategory == null,
                    onClick = { category = null },
                    label = { Text("All (${suggestions.size})") },
                )
            }
            items(categories.size) { i ->
                val (name, count) = categories[i].let { it.key to it.value }
                androidx.compose.material3.FilterChip(
                    selected = activeCategory == name,
                    onClick = { category = name },
                    label = { Text("$name ($count)") },
                )
            }
        }
        Button(
            onClick = onImport,
            enabled = progress == null,
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            Text(
                if (progress != null) "Checking ${progress.done}/${progress.total}" else "Import PWA txt",
            )
        }

        androidx.compose.foundation.lazy.LazyColumn(
            contentPadding = PaddingValues(16.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(
                items = shown,
                key = { _, it -> "pwa-${it.url}" },
            ) { index, pwa ->
                NiraCardRow(
                    title = pwa.name,
                    isTopRow = index == 0,
                    isBottomRow = index == shown.lastIndex,
                    showDivider = index != shown.lastIndex,
                    onClick = { onInstall(pwa) },
                    leading = {
                        SuggestionFavicon(
                            url = pwa.url,
                            iconUrl = pwa.iconUrl,
                            size = 32.dp,
                        )
                    },
                )
            }
        }
    }
}

private fun foldForSearch(text: String): String =
    java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
        .filter { it.isLetterOrDigit() }

private fun isSubsequence(needle: String, haystack: String): Boolean {
    var i = 0
    for (c in haystack) if (i < needle.length && needle[i] == c) i++
    return i == needle.length
}

private fun editDistanceAtMost(a: String, b: String, max: Int): Boolean {
    if (kotlin.math.abs(a.length - b.length) > max) return false
    var prev = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val cur = IntArray(b.length + 1)
        cur[0] = i
        for (j in 1..b.length) {
            cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        }
        prev = cur
    }
    return prev[b.length] <= max
}

/**
 * Case- and accent-insensitive fuzzy match over name, host and category; every query word must hit.
 * Lower is better: prefix 0, substring 1, typo 2, subsequence 3 (summed per word). Null means no match.
 */
private fun fuzzyScore(pwa: PwaSuggestionManager.PwaSuggestion, query: String): Int? {
    val words = query.lowercase().split(Regex("\\s+")).map { foldForSearch(it) }.filter { it.isNotEmpty() }
    if (words.isEmpty()) return 0
    val name = foldForSearch(pwa.name)
    val nameWords = pwa.name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).map { foldForSearch(it) }.filter { it.isNotEmpty() }
    val host = foldForSearch(pwa.url.substringAfter("://").substringBefore('/').removePrefix("www."))
    val other = foldForSearch(pwa.category + " " + pwa.description)
    var total = 0
    for (w in words) {
        total += when {
            name.startsWith(w) || nameWords.any { it.startsWith(w) } -> 0
            name.contains(w) || host.contains(w) -> 1
            other.contains(w) -> 1
            w.length >= 4 && nameWords.any { editDistanceAtMost(w, it.take(w.length + 1), if (w.length >= 7) 2 else 1) } -> 2
            w.length >= 3 && (isSubsequence(w, name) || isSubsequence(w, host)) -> 3
            else -> return null
        }
    }
    return total
}

/**
 * An installed web app's favicon: the icon file saved at install time,
 * then the centralized [FaviconLoader], with the globe glyph as its
 * placeholder while the load is in flight.
 */
@Composable
private fun InstalledWebAppFavicon(webApp: WebAppEntity) {
    val context = LocalContext.current
    val icon by produceState<Bitmap?>(initialValue = null, webApp.id, webApp.iconUrl) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.components.webAppManager.loadIconFromFile(webApp.iconUrl)
                    ?: FaviconLoader.loadFavicon(context, webApp.url)
                    ?: PwaIconFetcher.cached(webApp.url)
                    ?: PwaIconFetcher.discover(webApp.url)
            }.getOrNull()
        }
    }

    if (icon != null) {
        Image(
            bitmap = icon!!.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(4.dp)),
        )
    } else {
        Icon(
            imageVector = Icons.Default.Language,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * A suggestion's favicon on the PWA-optimized loader - the instant memory
 * cache first, then the Google service with fallbacks - with the globe
 * glyph as its placeholder while the load is in flight.
 */
@Composable
private fun SuggestionFavicon(url: String, iconUrl: String?, size: androidx.compose.ui.unit.Dp = 48.dp) {
    val context = LocalContext.current
    val icon by produceState<Bitmap?>(initialValue = (iconUrl ?: url).let { PwaIconFetcher.cached(it) }, url, iconUrl) {
        if (value != null) return@produceState
        value = FaviconLoader.getFromMemorySync(context, url)
            ?: iconUrl?.let { withContext(Dispatchers.IO) { PwaIconFetcher.load(it) } }
            ?: withContext(Dispatchers.IO) { PwaIconFetcher.cached(url) ?: PwaIconFetcher.discover(url) }
            ?: FaviconLoader.loadFaviconForPwaWithRetry(context, url, size = 64)
    }

    if (icon != null) {
        Image(
            bitmap = icon!!.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(size).clip(RoundedCornerShape(6.dp)),
        )
    } else {
        Icon(
            imageVector = Icons.Default.Language,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(size),
        )
    }
}
