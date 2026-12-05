package com.prirai.android.nira.search.awesomebar

import mozilla.components.browser.icons.BrowserIcons
import mozilla.components.concept.awesomebar.AwesomeBar
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.storage.HistoryStorage
import mozilla.components.feature.awesomebar.provider.HistoryStorageSuggestionProvider
import mozilla.components.feature.session.SessionUseCases

/**
 * Upstream history suggestions without the edit arrow, with removal enabled so the
 * address bar can delete visits.
 */
class NiraHistorySuggestionProvider(
    historyStorage: HistoryStorage,
    loadUrlUseCase: SessionUseCases.LoadUrlUseCase,
    icons: BrowserIcons? = null,
    engine: Engine? = null,
    maxNumberOfSuggestions: Int = 20,
    suggestionsHeader: String? = null,
) : AwesomeBar.SuggestionProvider {

    private val delegate = HistoryStorageSuggestionProvider(
        historyStorage = historyStorage,
        loadUrlUseCase = loadUrlUseCase,
        icons = icons,
        engine = engine,
        maxNumberOfSuggestions = maxNumberOfSuggestions,
        showEditSuggestion = false,
        suggestionsHeader = suggestionsHeader,
    )

    // Suggestions carry the delegate as their provider, so the ids must match.
    override val id: String = delegate.id

    override fun groupTitle(): String? = delegate.groupTitle()

    override suspend fun onInputChanged(text: String): List<AwesomeBar.Suggestion> =
        delegate.onInputChanged(text).map { it.copy(isRemovalAllowed = true) }
}
