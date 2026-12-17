@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.prirai.android.nira.settings.fragment

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.prirai.android.nira.R
import com.prirai.android.nira.backup.BookmarkHtml
import com.prirai.android.nira.backup.FullBackup
import com.prirai.android.nira.backup.ResetItem
import com.prirai.android.nira.backup.ResetManager
import com.prirai.android.nira.backup.SettingsBackup
import com.prirai.android.nira.backup.WebAppBackup
import com.prirai.android.nira.browser.bookmark.repository.BookmarkManager
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.browser.profile.ProfileExportManager
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.ui.components.NiraAlertDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Import, export and reset, grouped by action rather than by data type. */
class ImportExportSettingsFragment : BaseSettingsFragment() {

    private var pendingProfile: BrowserProfile? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, s: String?) {
        addPreferencesFromResource(R.xml.preferences_import_export)

        clickablePreference("import_bookmarks") { pickFile(IMPORT_BOOKMARKS) }
        clickablePreference("import_settings") { pickFile(IMPORT_SETTINGS) }
        clickablePreference("import_profile") { pickFile(IMPORT_PROFILE) }
        clickablePreference("import_webapps") { pickFile(IMPORT_WEBAPPS) }
        clickablePreference("import_backup") { pickFile(IMPORT_BACKUP) }

        clickablePreference("export_bookmarks") { createFile(EXPORT_BOOKMARKS, "text/html", "nira-bookmarks.html") }
        clickablePreference("export_settings") { createFile(EXPORT_SETTINGS, "application/json", "nira-settings.json") }
        clickablePreference("export_profile") { chooseProfileToExport() }
        clickablePreference("export_webapps") { createFile(EXPORT_WEBAPPS, "application/json", "nira-webapps.json") }
        clickablePreference("export_backup") { createFile(EXPORT_BACKUP, "application/zip", "nira-backup.zip") }

        clickablePreference("reset_data") { showResetDialog() }
    }

    private fun pickFile(code: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra("android.content.extra.SHOW_ADVANCED", true)
        }
        startActivityForResult(intent, code)
    }

    private fun createFile(code: Int, mime: String, name: String) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_TITLE, name)
            putExtra("android.content.extra.SHOW_ADVANCED", true)
        }
        startActivityForResult(intent, code)
    }

    private fun chooseProfileToExport() {
        val profiles = ProfileManager.getInstance(requireContext()).getAllProfiles()
        showNiraDialog { onDismiss ->
            NiraAlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        text = stringResource(R.string.ie_choose_profile),
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                    )
                },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        profiles.forEach { profile ->
                            Text(
                                text = profile.name,
                                style = MaterialTheme.typography.bodyLargeEmphasized,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        pendingProfile = profile
                                        val safe = profile.name.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
                                        createFile(EXPORT_PROFILE, "application/zip", "nira-profile-$safe.zip")
                                    }
                                    .padding(vertical = 14.dp),
                            )
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }

    private fun showResetDialog() {
        val labels = listOf(
            ResetItem.HISTORY to R.string.ie_reset_history,
            ResetItem.BOOKMARKS to R.string.ie_reset_bookmarks,
            ResetItem.SETTINGS to R.string.ie_reset_settings,
            ResetItem.COOKIES to R.string.ie_reset_cookies,
            ResetItem.CACHE to R.string.ie_reset_cache,
            ResetItem.PERMISSIONS to R.string.ie_reset_permissions,
            ResetItem.WEB_APPS to R.string.ie_reset_webapps,
            ResetItem.PROFILES to R.string.ie_reset_profiles,
        )
        showNiraDialog { onDismiss ->
            val selected = remember { mutableStateListOf<ResetItem>() }
            NiraAlertDialog(
                onDismissRequest = onDismiss,
                title = {
                    Text(
                        text = stringResource(R.string.ie_reset_title),
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                    )
                },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            text = stringResource(R.string.ie_reset_message),
                            style = MaterialTheme.typography.bodyMediumEmphasized,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        labels.forEach { (item, label) ->
                            val toggle = { if (item in selected) selected.remove(item) else selected.add(item) }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { toggle() }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = item in selected, onCheckedChange = { toggle() })
                                Text(
                                    text = stringResource(label),
                                    style = MaterialTheme.typography.bodyLargeEmphasized,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = selected.isNotEmpty(),
                        onClick = {
                            onDismiss()
                            reset(selected.toSet())
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(stringResource(R.string.ie_reset_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }

    private fun reset(items: Set<ResetItem>) {
        val context = requireContext().applicationContext
        val activity = requireActivity()
        run(context) {
            val recreate = ResetManager.reset(context, items)
            toast(context, context.getString(R.string.ie_done))
            if (recreate) activity.recreate()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri == null) return
        val context = requireContext().applicationContext
        val activity = requireActivity()

        when (requestCode) {
            IMPORT_BOOKMARKS -> run(context) {
                val html = readText(context, uri)
                val added = withContext(Dispatchers.IO) {
                    BookmarkHtml.import(BookmarkManager.getInstance(context), html)
                }
                toast(context, context.getString(R.string.ie_bookmarks_imported, added))
            }

            EXPORT_BOOKMARKS -> run(context) {
                writeText(context, uri, BookmarkHtml.export(BookmarkManager.getInstance(context)))
                toast(context, context.getString(R.string.ie_done))
            }

            IMPORT_SETTINGS -> run(context) {
                val json = readText(context, uri)
                withContext(Dispatchers.IO) { SettingsBackup.import(context, json) }
                toast(context, context.getString(R.string.ie_done))
                activity.recreate()
            }

            EXPORT_SETTINGS -> run(context) {
                writeText(context, uri, SettingsBackup.export(context))
                toast(context, context.getString(R.string.ie_done))
            }

            IMPORT_PROFILE -> run(context) {
                val result = ProfileExportManager.getInstance(context).importProfile(uri)
                toast(context, context.getString(R.string.ie_profile_imported, result.profile.name, result.tabs))
            }

            EXPORT_PROFILE -> run(context) {
                val profile = pendingProfile ?: return@run
                pendingProfile = null
                ProfileExportManager.getInstance(context).exportProfileTo(profile, uri)
                toast(context, context.getString(R.string.ie_done))
            }

            IMPORT_WEBAPPS -> run(context) {
                val result = WebAppBackup.import(context, readText(context, uri))
                toast(
                    context,
                    context.getString(R.string.ie_webapps_imported, result.installed, result.skipped, result.imported),
                )
            }

            EXPORT_WEBAPPS -> run(context) {
                writeText(context, uri, WebAppBackup.export(context))
                toast(context, context.getString(R.string.ie_done))
            }

            IMPORT_BACKUP -> run(context) {
                val s = FullBackup(context).restore(uri)
                toast(
                    context,
                    context.getString(R.string.ie_backup_restored, s.profiles, s.tabs, s.bookmarks, s.webApps, s.importedSites),
                )
                activity.recreate()
            }

            EXPORT_BACKUP -> run(context) {
                FullBackup(context).export(uri)
                toast(context, context.getString(R.string.ie_done))
            }
        }
    }

    /** Runs [block] off the click handler, reporting any failure as a toast. */
    private fun run(context: android.content.Context, block: suspend () -> Unit) {
        lifecycleScope.launch {
            try {
                block()
            } catch (e: Exception) {
                Log.e(TAG, "Import/export failed", e)
                toast(context, context.getString(R.string.ie_failed, e.message ?: e.javaClass.simpleName))
            }
        }
    }

    private fun toast(context: android.content.Context, text: String) =
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    private suspend fun readText(context: android.content.Context, uri: Uri): String = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: throw IllegalArgumentException("Cannot open file")
    }

    private suspend fun writeText(context: android.content.Context, uri: Uri, text: String) =
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                ?: throw IllegalArgumentException("Cannot open file")
        }

    private companion object {
        const val TAG = "ImportExport"
        const val IMPORT_BOOKMARKS = 1
        const val EXPORT_BOOKMARKS = 2
        const val IMPORT_SETTINGS = 3
        const val EXPORT_SETTINGS = 4
        const val IMPORT_PROFILE = 5
        const val EXPORT_PROFILE = 6
        const val IMPORT_WEBAPPS = 7
        const val EXPORT_WEBAPPS = 8
        const val IMPORT_BACKUP = 9
        const val EXPORT_BACKUP = 10
    }
}
