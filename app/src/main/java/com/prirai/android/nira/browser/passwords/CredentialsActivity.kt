package com.prirai.android.nira.browser.passwords

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.PersistableBundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.ext.enableEdgeToEdgeMode
import com.prirai.android.nira.preferences.UserPreferences
import com.prirai.android.nira.theme.ThemeManager
import com.prirai.android.nira.ui.components.NiraAlertDialog
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraSearchField
import com.prirai.android.nira.ui.components.NiraSheetHeader
import com.prirai.android.nira.ui.theme.NiraTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mozilla.components.concept.storage.Login
import mozilla.components.concept.storage.LoginEntry

/** Firefox credentials: saved passwords, credit cards and addresses, behind the device lock. */
class CredentialsActivity : AppCompatActivity() {
    private var unlocked by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdgeMode()
        setContent {
            val prefs = UserPreferences(this)
            NiraTheme(
                darkTheme = ThemeManager.isDarkMode(this),
                amoledMode = prefs.amoledMode,
                dynamicColor = prefs.dynamicColors,
            ) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    if (unlocked) CredentialsScreen(initialTab = intent.getIntExtra("tab", 0), onClose = { finish() })
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!UserPreferences(this).passwordLockEnabled || DeviceLock.isUnlocked()) {
            unlocked = true
        } else {
            DeviceLock.authenticate(this) { ok -> if (ok) unlocked = true else finish() }
        }
    }

    override fun onStop() {
        super.onStop()
        if (UserPreferences(this).passwordLockEnabled) unlocked = false
    }
}

/** Runs [action] right away if the lock is open, otherwise after a successful device-lock prompt. */
internal fun Context.withUnlock(action: () -> Unit) {
    if (!UserPreferences(this).passwordLockEnabled || DeviceLock.isUnlocked()) {
        action()
    } else {
        DeviceLock.authenticate { ok -> if (ok) action() }
    }
}

internal fun Context.copySecret(label: String, value: String, sensitive: Boolean) {
    val clip = ClipData.newPlainText(label, value)
    if (sensitive) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
    }
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
}

@Composable
private fun CredentialsScreen(initialTab: Int, onClose: () -> Unit) {
    var tab by remember { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
    var addRequest by remember { mutableIntStateOf(0) }
    val titles = listOf(R.string.passwords_title, R.string.credit_cards_title, R.string.addresses_title)
    val addLabels = listOf(R.string.passwords_add, R.string.cards_add, R.string.addresses_add)

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        NiraSheetHeader(
            title = stringResource(R.string.credentials_title),
            onClose = onClose,
            showDragHandle = false,
            actions = {
                IconButton(onClick = { addRequest++ }) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(addLabels[tab]))
                }
            },
        )
        androidx.compose.material3.TabRow(
            selectedTabIndex = tab,
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
        ) {
            titles.forEachIndexed { i, t ->
                androidx.compose.material3.Tab(
                    selected = tab == i,
                    onClick = { tab = i },
                    text = { Text(stringResource(t)) },
                )
            }
        }
        when (tab) {
            0 -> PasswordsTab(addRequest)
            1 -> CardsTab(addRequest)
            else -> AddressesTab(addRequest)
        }
    }
}

@Composable
private fun PasswordsTab(addRequest: Int) {
    val context = LocalContext.current
    val storage = context.components.passwordsStorage
    val scope = rememberCoroutineScope()
    var logins by remember { mutableStateOf<List<Login>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Login?>(null) }
    var adding by remember { mutableStateOf(false) }
    val query = rememberTextFieldState()

    LaunchedEffect(addRequest) { if (addRequest > 0) adding = true }
    LaunchedEffect(refresh) {
        logins = withContext(Dispatchers.IO) { runCatching { storage.list() }.getOrDefault(emptyList()) }
            .sortedBy { it.origin.lowercase() }
    }

    val filter = query.text.toString().trim()
    val shown = if (filter.isEmpty()) logins else logins.filter {
        it.origin.contains(filter, true) || it.username.contains(filter, true)
    }

    Column(Modifier.fillMaxSize()) {
        NiraSearchField(
            state = query,
            placeholder = stringResource(R.string.passwords_search),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        )
        if (shown.isEmpty()) {
            Text(
                stringResource(if (logins.isEmpty()) R.string.passwords_empty else R.string.passwords_no_match),
                modifier = Modifier.padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(shown, key = { _, l -> l.guid }) { index, login ->
                NiraCardRow(
                    title = login.origin.removePrefix("https://").removePrefix("http://"),
                    isTopRow = index == 0,
                    isBottomRow = index == shown.lastIndex,
                    showDivider = index != shown.lastIndex,
                    minRowHeight = 64.dp,
                    dividerIndent = 16.dp,
                    onClick = { selected = login },
                    leading = { Icon(Icons.Default.Language, contentDescription = null) },
                    subtitle = {
                        Text(
                            login.username.ifEmpty { stringResource(R.string.passwords_no_username) },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        }
    }

    if (adding) {
        LoginEditor(
            initial = null,
            onDismiss = { adding = false },
            onSave = { entry ->
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { storage.add(entry) } }
                    refresh++
                }
                adding = false
            },
        )
    }
    selected?.let { login ->
        LoginDetails(
            login = login,
            onDismiss = { selected = null },
            onSave = { entry ->
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { storage.update(login.guid, entry) } }
                    refresh++
                }
                selected = null
            },
            onDelete = {
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { storage.delete(login.guid) } }
                    refresh++
                }
                selected = null
            },
        )
    }
}

@Composable
private fun LoginDetails(login: Login, onDismiss: () -> Unit, onSave: (LoginEntry) -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    var editing by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    if (editing) {
        LoginEditor(initial = login, onDismiss = { editing = false }, onSave = onSave)
        return
    }
    NiraAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(login.origin.removePrefix("https://").removePrefix("http://")) },
        text = {
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.passwords_username), style = MaterialTheme.typography.labelMedium)
                        Text(login.username.ifEmpty { "—" })
                    }
                    IconButton(onClick = { context.copySecret("username", login.username, false) }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.passwords_copy_username))
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.passwords_password), style = MaterialTheme.typography.labelMedium)
                        Text(if (revealed) login.password else "••••••••")
                    }
                    IconButton(onClick = {
                        if (revealed) revealed = false else context.withUnlock { revealed = true }
                    }) {
                        Icon(
                            if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = stringResource(R.string.passwords_reveal),
                        )
                    }
                    IconButton(onClick = { context.withUnlock { context.copySecret("password", login.password, true) } }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.passwords_copy_password))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { editing = true }) { Text(stringResource(R.string.passwords_edit)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Default.Delete, contentDescription = null)
                    Text(stringResource(R.string.passwords_delete))
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.passwords_close)) }
            }
        },
    )
    if (confirmDelete) {
        NiraAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.passwords_delete_title)) },
            text = { Text(stringResource(R.string.passwords_delete_message)) },
            confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.passwords_delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun LoginEditor(initial: Login?, onDismiss: () -> Unit, onSave: (LoginEntry) -> Unit) {
    var site by remember { mutableStateOf(initial?.origin ?: "https://") }
    var user by remember { mutableStateOf(initial?.username ?: "") }
    var pass by remember { mutableStateOf(initial?.password ?: "") }
    var show by remember { mutableStateOf(initial == null) }
    val valid = site.length > 8 && pass.isNotEmpty()

    NiraAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.passwords_add else R.string.passwords_edit)) },
        text = {
            Column {
                OutlinedTextField(
                    value = site, onValueChange = { site = it }, singleLine = true,
                    label = { Text(stringResource(R.string.passwords_site)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    enabled = initial == null,
                )
                OutlinedTextField(
                    value = user, onValueChange = { user = it }, singleLine = true,
                    label = { Text(stringResource(R.string.passwords_username)) },
                )
                OutlinedTextField(
                    value = pass, onValueChange = { pass = it }, singleLine = true,
                    label = { Text(stringResource(R.string.passwords_password)) },
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) {
                            Icon(
                                if (show) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = stringResource(R.string.passwords_reveal),
                            )
                        }
                    },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    val origin = site.trim().trimEnd('/')
                    onSave(
                        LoginEntry(
                            origin = origin,
                            formActionOrigin = initial?.formActionOrigin ?: origin,
                            httpRealm = initial?.httpRealm,
                            usernameField = initial?.usernameField ?: "",
                            passwordField = initial?.passwordField ?: "",
                            username = user,
                            password = pass,
                        ),
                    )
                },
            ) { Text(stringResource(R.string.passwords_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
