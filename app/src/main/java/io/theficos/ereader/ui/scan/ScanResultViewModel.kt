package io.theficos.ereader.ui.scan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.ai.AiRepository
import io.theficos.ereader.ui.UiText
import io.theficos.ereader.ui.bookdetail.InsightUiState
import io.theficos.ereader.ui.bookdetail.insightErrorMessage
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Drives the scan-result screen.
 *
 * The metadata + affinity verdict come pre-resolved from the scan flow (held
 * in [data]); this VM owns only the on-demand "Get full insight" action. That
 * action calls [AiRepository.lookupInsight] with an `isbn:<isbn13>` identity —
 * the same identity the scan used for affinity, so a later library download of
 * the same book promotes onto the cached insight row.
 *
 * Insight is hidden until the user asks for it (cost gate) and when AI is not
 * configured / opted out, mirroring the book-detail screen's gating.
 */
class ScanResultViewModel(
    val data: ScanResultData,
    private val ai: AiRepository,
) : ViewModel() {

    private val _insight = MutableStateFlow<InsightUiState>(InsightUiState.Hidden)
    val insight: StateFlow<InsightUiState> = _insight.asStateFlow()

    /** Whether the server writes insights for this reader; null until it has said. */
    val insightAvailable: StateFlow<Boolean?> =
        combine(ai.config, ai.configFailed, ai.preferences) { config, failed, preferences ->
            when {
                failed || config?.configured == false || preferences?.aiEnabled == false -> false
                config != null && preferences != null -> true
                else -> null
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun loadInsight() {
        if (insightAvailable.value != true) {
            _insight.value = InsightUiState.Hidden
            return
        }
        val isbn13 = data.isbn13.takeIf { it.isNotBlank() } ?: run {
            _insight.value = InsightUiState.Error(uiText(R.string.bookdetail_couldn_t_generate_insights_2))
            return
        }
        val identity = DocumentIdentity(metadataId = "isbn:$isbn13", isbn = isbn13)
        _insight.value = InsightUiState.Loading
        viewModelScope.launch {
            runCatching { ai.lookupInsight(identity, data.bundle) }
                .onSuccess { resp ->
                    _insight.value = InsightUiState.Loaded(resp.payload, resp.sources)
                }
                .onFailure { e ->
                    val msg = insightErrorMessage(e)
                    _insight.value = InsightUiState.Error(msg)
                }
        }
    }

    fun retryInsight() = loadInsight()
}
