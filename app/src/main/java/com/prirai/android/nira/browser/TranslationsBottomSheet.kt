package com.prirai.android.nira.browser

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.preferences.UserPreferences
import com.prirai.android.nira.theme.ThemeManager
import com.prirai.android.nira.ui.components.NiraActionButton
import com.prirai.android.nira.ui.components.NiraCardRow
import com.prirai.android.nira.ui.components.NiraSheetHeader
import com.prirai.android.nira.ui.theme.NiraTheme
import mozilla.components.browser.state.action.TranslationsAction
import mozilla.components.browser.state.selector.findTab
import mozilla.components.browser.state.state.TranslationsState
import mozilla.components.concept.engine.translate.Language
import mozilla.components.concept.engine.translate.TranslationOperation
import mozilla.components.concept.engine.translate.TranslationOptions
import java.util.Locale

/**
 * Page translation sheet driven by the Android Components translations state, like Fenix's
 * translations dialog: pick source and target languages, translate, or restore the original.
 */
class TranslationsBottomSheet : BottomSheetDialogFragment() {

    private val tabId get() = requireArguments().getString(ARG_TAB_ID).orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.AppBottomSheetDialogTheme)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            val context = LocalContext.current
            val prefs = UserPreferences(context)
            NiraTheme(
                darkTheme = ThemeManager.isDarkMode(context),
                amoledMode = prefs.amoledMode,
                dynamicColor = prefs.dynamicColors,
            ) {
                TranslationsContent(tabId = tabId, onClose = ::dismiss)
            }
        }
    }

    companion object {
        const val TAG = "TranslationsBottomSheet"
        private const val ARG_TAB_ID = "tab_id"

        fun newInstance(tabId: String) = TranslationsBottomSheet().apply {
            arguments = Bundle().apply { putString(ARG_TAB_ID, tabId) }
        }
    }
}

private enum class Picking { NONE, FROM, TO }

@Composable
private fun TranslationsContent(tabId: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val store = context.components.store
    val state by store.stateFlow.collectAsState()
    val translations: TranslationsState = state.findTab(tabId)?.translationsState ?: TranslationsState()
    val supported = state.translationEngine.supportedLanguages

    // The engine only reports languages once asked; the request is idempotent.
    LaunchedEffect(tabId) {
        if (supported == null) {
            store.dispatch(
                TranslationsAction.OperationRequestedAction(tabId, TranslationOperation.FETCH_SUPPORTED_LANGUAGES),
            )
        }
    }

    val detected = translations.translationEngineState?.detectedLanguages
    val fromLanguages = supported?.fromLanguages.orEmpty()
    val toLanguages = supported?.toLanguages.orEmpty()

    var from by remember(fromLanguages, detected) {
        mutableStateOf(fromLanguages.find { it.code == detected?.documentLangTag })
    }
    var to by remember(toLanguages, detected) {
        val preferred = detected?.userPreferredLangTag?.takeIf { it.isNotBlank() }
            ?: Locale.getDefault().language
        mutableStateOf(toLanguages.find { it.code == preferred })
    }
    var picking by remember { mutableStateOf(Picking.NONE) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 16.dp),
    ) {
        if (picking != Picking.NONE) {
            val isFrom = picking == Picking.FROM
            val languages = if (isFrom) fromLanguages else toLanguages
            val current = if (isFrom) from else to
            NiraSheetHeader(
                title = stringResource(if (isFrom) R.string.translate_from else R.string.translate_to),
                onClose = onClose,
                onBack = { picking = Picking.NONE },
            )
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp).padding(top = 8.dp)) {
                itemsIndexed(languages, key = { _, language -> language.code }) { index, language ->
                    NiraCardRow(
                        title = language.displayName(),
                        isTopRow = index == 0,
                        isBottomRow = index == languages.lastIndex,
                        showDivider = index != languages.lastIndex,
                        selected = language.code == current?.code,
                        dividerIndent = 16.dp,
                        onClick = {
                            if (isFrom) from = language else to = language
                            picking = Picking.NONE
                        },
                        trailing = {
                            if (language.code == current?.code) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                    )
                }
            }
            return@Column
        }

        NiraSheetHeader(
            title = stringResource(
                if (translations.isTranslated) R.string.show_original_page else R.string.translate_page,
            ),
            onClose = onClose,
            leadingIcon = null,
        )

        Column(modifier = Modifier.padding(top = 12.dp)) {
            if (translations.isTranslated) {
                val pair = translations.translationEngineState?.requestedTranslationPair
                val names = listOf(pair?.fromLanguage, pair?.toLanguage).map { code ->
                    (fromLanguages + toLanguages).find { it.code == code }?.displayName() ?: code
                }
                NiraCardRow(
                    title = names.filterNotNull().joinToString("  →  "),
                    isTopRow = true,
                    isBottomRow = true,
                    showDivider = false,
                )
                Spacer(Modifier.height(16.dp))
                NiraActionButton(
                    text = stringResource(R.string.show_original_page),
                    enabled = !translations.isRestoreProcessing,
                    onClick = {
                        store.dispatch(TranslationsAction.TranslateRestoreAction(tabId))
                        onClose()
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            } else {
                LanguageRow(
                    label = stringResource(R.string.translate_from),
                    value = from?.displayName(),
                    isTop = true,
                    enabled = fromLanguages.isNotEmpty(),
                    onClick = { picking = Picking.FROM },
                )
                LanguageRow(
                    label = stringResource(R.string.translate_to),
                    value = to?.displayName(),
                    isTop = false,
                    enabled = toLanguages.isNotEmpty(),
                    onClick = { picking = Picking.TO },
                )
                Spacer(Modifier.height(16.dp))

                if (translations.translationError != null) {
                    Text(
                        text = stringResource(R.string.translate_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
                    )
                }

                val ready = from != null && to != null && from?.code != to?.code
                NiraActionButton(
                    text = stringResource(if (translations.isTranslateProcessing) R.string.translating else R.string.translate_page),
                    enabled = ready && !translations.isTranslateProcessing,
                    onClick = {
                        store.dispatch(
                            TranslationsAction.TranslateAction(
                                tabId = tabId,
                                fromLanguage = from!!.code,
                                toLanguage = to!!.code,
                                options = null as TranslationOptions?,
                            ),
                        )
                        onClose()
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun LanguageRow(
    label: String,
    value: String?,
    isTop: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    NiraCardRow(
        title = label,
        isTopRow = isTop,
        isBottomRow = !isTop,
        showDivider = isTop,
        dividerIndent = 16.dp,
        onClick = if (enabled) onClick else null,
        trailing = {
            Text(
                text = value ?: stringResource(R.string.translate_select_language),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp),
            )
        },
    )
}

private fun Language.displayName() = localizedDisplayName ?: code
