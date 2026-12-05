@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.prirai.android.nira.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.ui.components.NiraActionButton
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraSectionHeader
import com.prirai.android.nira.ui.components.NiraSheetHeader
import com.prirai.android.nira.ui.components.NiraWindowDialogFragment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import mozilla.components.browser.state.selector.selectedTab

/** Summarize the current page with a user-configured endpoint, or hand it to a web chatbot. */
class AiAssistantDialogFragment : NiraWindowDialogFragment() {

    @Composable
    override fun WindowContent() {
        val context = LocalContext.current
        val prefs = remember { AiPreferences(context) }
        val tab = remember { context.components.store.state.selectedTab }
        var settings by remember { mutableStateOf(false) }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp, max = 640.dp),
        ) {
            NiraSheetHeader(
                title = stringResource(if (settings) R.string.ai_settings else R.string.ai_assistant),
                onClose = ::dismiss,
                onBack = if (settings) ({ settings = false }) else null,
                showClose = false,
            )
            if (settings) {
                SettingsPane(prefs)
            } else {
                MainPane(
                    prefs = prefs,
                    url = tab?.content?.url.orEmpty(),
                    title = tab?.content?.title.orEmpty(),
                    onOpenProvider = { provider, prompt ->
                        openProvider(context, provider, prompt, tab?.content?.private ?: false, tab?.contextId, tab?.id)
                    },
                    onConfigure = { settings = true },
                )
            }
        }
    }

    private fun openProvider(context: Context, provider: AiProvider, prompt: String, private: Boolean, contextId: String?, parentId: String?) {
        if (provider.urlTemplate == null) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("prompt", prompt))
            Toast.makeText(context, R.string.ai_prompt_copied, Toast.LENGTH_LONG).show()
        }
        context.components.tabsUseCases.addTab.invoke(
            provider.urlFor(prompt),
            selectTab = true,
            private = private,
            parentId = parentId,
            contextId = contextId,
        )
        dismiss()
    }
}

@Composable
private fun MainPane(
    prefs: AiPreferences,
    url: String,
    title: String,
    onOpenProvider: (AiProvider, String) -> Unit,
    onConfigure: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var output by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var providerId by remember { mutableStateOf(prefs.providerId) }
    val provider = AiProviders.byId(providerId)
    val noText = stringResource(R.string.ai_no_page_text)
    val summarizePrompt = stringResource(R.string.ai_prompt_summarize)
    val askPrompt = stringResource(R.string.ai_prompt_ask)

    fun promptFor(task: String, text: PageText?): String = buildString {
        append(task).append("\n\n").append(title.ifBlank { url }).append('\n').append(url)
        if (text != null) append("\n\n").append(text.text.take(3000))
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        item(key = "header-summary") { NiraSectionHeader(stringResource(R.string.ai_summarize_here)) }
        item(key = "summary") {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!prefs.hasEndpoint) {
                    Text(
                        stringResource(R.string.ai_no_endpoint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    NiraActionButton(
                        text = stringResource(if (running) R.string.ai_summarizing else R.string.ai_summarize_here),
                        enabled = !running,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            output = ""
                            status = null
                            running = true
                            scope.launch {
                                try {
                                    val page = PageTextBridge.pageText(url)
                                    if (page == null) {
                                        status = noText
                                    } else {
                                        AiClient.summarize(prefs, page.title.ifBlank { title }, url, page.text)
                                            .collect { output += it }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    status = e.message ?: e.javaClass.simpleName
                                } finally {
                                    running = false
                                }
                            }
                        },
                    )
                    if (output.isNotEmpty() || status != null) {
                        Surface(
                            shape = MaterialTheme.shapes.extraLarge,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            tonalElevation = 1.dp,
                        ) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 280.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                            ) {
                                Text(
                                    status ?: output,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (status != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        if (output.isNotEmpty() && !running) {
                            FilledTonalButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("summary", output))
                            }) {
                                Icon(Icons.Rounded.ContentCopy, null, Modifier.padding(end = 8.dp))
                                Text(stringResource(R.string.ai_copy))
                            }
                        }
                    }
                }
            }
        }

        item(key = "header-chatbot") { NiraSectionHeader(stringResource(R.string.ai_open_in_chatbot)) }
        itemsIndexed(AiProviders.all, key = { _, p -> "provider-${p.id}" }) { index, p ->
            NiraCardRow(
                title = p.name,
                isTopRow = index == 0,
                isBottomRow = index == AiProviders.all.lastIndex,
                showDivider = index != AiProviders.all.lastIndex,
                selected = p.id == providerId,
                onClick = { providerId = p.id; prefs.providerId = p.id },
                trailing = {
                    if (p.id == providerId) Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                },
            )
        }
        item(key = "chatbot-actions") {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NiraActionButton(
                    text = stringResource(R.string.ai_summarize),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch { onOpenProvider(provider, promptFor(summarizePrompt, PageTextBridge.pageText(url))) }
                    },
                )
                FilledTonalButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch { onOpenProvider(provider, promptFor(askPrompt, PageTextBridge.pageText(url))) }
                    },
                ) { Text(stringResource(R.string.ai_ask)) }
            }
        }

        item(key = "header-settings") { NiraSectionHeader(stringResource(R.string.ai_settings)) }
        item(key = "settings") {
            NiraCardRow(
                title = stringResource(if (prefs.hasEndpoint) R.string.ai_settings else R.string.ai_set_up_endpoint),
                isTopRow = true,
                isBottomRow = true,
                showDivider = false,
                minRowHeight = 56.dp,
                onClick = onConfigure,
                leading = { Icon(Icons.Rounded.Settings, null, tint = MaterialTheme.colorScheme.primary) },
            )
        }
    }
}

@Composable
private fun SettingsPane(prefs: AiPreferences) {
    var endpoint by remember { mutableStateOf(prefs.endpoint) }
    var key by remember { mutableStateOf(prefs.apiKey) }
    var model by remember { mutableStateOf(prefs.model) }
    Column(
        modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.ai_settings_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        OutlinedTextField(
            value = endpoint,
            onValueChange = { endpoint = it; prefs.endpoint = it },
            label = { Text(stringResource(R.string.ai_endpoint)) },
            placeholder = { Text("https://api.openai.com/v1") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = model,
            onValueChange = { model = it; prefs.model = it },
            label = { Text(stringResource(R.string.ai_model)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = key,
            onValueChange = { key = it; prefs.apiKey = it },
            label = { Text(stringResource(R.string.ai_api_key)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
