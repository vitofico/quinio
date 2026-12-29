package io.theficos.ereader.ui.bookdetail

import androidx.core.text.HtmlCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.theficos.ereader.core.metadata.MetadataBundle
import io.theficos.ereader.core.metadata.OpfMetadataExtractor
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.Progress
import io.theficos.ereader.data.ai.AiHttpException
import io.theficos.ereader.data.ai.AiQuotaException
import io.theficos.ereader.data.ai.AiRepository
import io.theficos.ereader.data.ai.BookDetails
import io.theficos.ereader.data.ai.BookDetailsRepository
import io.theficos.ereader.data.ai.BookInsightPayload
import io.theficos.ereader.data.ai.COVER_DRAW
import io.theficos.ereader.data.ai.COVER_FIND
import io.theficos.ereader.data.ai.COVER_KEEP
import io.theficos.ereader.data.ai.COVER_PAINT
import io.theficos.ereader.data.ai.Citation
import io.theficos.ereader.data.ai.CoverCandidate
import io.theficos.ereader.data.ai.DETAILS_FIELDS
import io.theficos.ereader.data.ai.DetailsBook
import io.theficos.ereader.data.ai.DetailsResponse
import io.theficos.ereader.data.ai.FIELD_AUTHORS
import io.theficos.ereader.data.ai.FIELD_DESCRIPTION
import io.theficos.ereader.data.ai.FIELD_SERIES
import io.theficos.ereader.data.ai.FIELD_TITLE
import io.theficos.ereader.data.ai.ORIGIN_OPEN_LIBRARY
import io.theficos.ereader.data.ai.aiIdentity
import io.theficos.ereader.data.ai.shownWith
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.ProgressRepository
import io.theficos.ereader.ui.UiText
import io.theficos.ereader.ui.stats.ReadingStatsRepository
import io.theficos.ereader.ui.stats.statsKey
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.math.BigDecimal
import java.net.SocketTimeoutException
import java.util.UUID

sealed interface InsightUiState {
    data object Hidden : InsightUiState
    data object Loading : InsightUiState
    data class Loaded(val payload: BookInsightPayload, val sources: List<Citation>) : InsightUiState
    data class Error(val message: UiText) : InsightUiState
}

/**
 * Found and tidied details. [available]: the reader may ask for a tidy now. [stored]: the
 * answer kept for this book. [outcome] is the result of the last book detail action.
 */
data class DetailsUiState(
    val available: Boolean = false,
    val stored: BookDetails? = null,
    val improving: Boolean = false,
    val canChooseCover: Boolean = false,
    val legacyCover: DetailsResponse? = null,
    val coverSheet: CoverSheetState? = null,
    val outcome: List<UiText> = emptyList(),
) {
    /** The found details in use, or null when the book shows its own. */
    val shown: BookDetails? get() = stored?.takeUnless { it.useOriginal && !it.hasSelectedCover }
}

data class CoverSheetState(
    val options: List<String>,
    val choice: String = COVER_KEEP,
    val canRegenerate: Boolean = false,
    val currentIsIllustrated: Boolean = false,
    val artRequestId: String? = null,
    val waitingForArt: Boolean = false,
    val legacy: DetailsResponse? = null,
    val candidate: CoverCandidate? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val error: UiText? = null,
) {
    val canSave: Boolean get() = candidate?.path != null && !loading && !saving
}

data class BookDetailState(
    val document: Document? = null,
    val metadata: MetadataBundle? = null,
    val progress: Progress? = null,
    val fileSizeBytes: Long? = null,
    val insight: InsightUiState = InsightUiState.Hidden,
    val details: DetailsUiState = DetailsUiState(),
    /** About how long the rest takes at the reader's pace, from the reading statistics. */
    val timeLeftSeconds: Long? = null,
)

class BookDetailViewModel(
    private val documentId: Long,
    private val documents: DocumentRepository,
    private val progress: ProgressRepository,
    private val ai: AiRepository,
    private val details: BookDetailsRepository,
    private val openOpfBytes: suspend (Document) -> ByteArray?,
    private val readingStats: ReadingStatsRepository? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(BookDetailState())
    val state: StateFlow<BookDetailState> = _state.asStateFlow()
    private var coverJob: Job? = null
    private val insightAttempts = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            progress.observe(documentId).collect { progress ->
                _state.update { it.copy(progress = progress) }
            }
        }
        viewModelScope.launch {
            combine(details.available, details.observe(documentId), ai.config, ::Triple)
                .collect { (available, stored, config) ->
                    _state.update {
                        it.copy(details = it.details.copy(
                            available = available,
                            stored = stored,
                            canChooseCover = available && config?.coverChoiceSupported == true,
                        ))
                    }
                }
        }
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val doc = documents.findById(documentId) ?: run {
            _state.update { it.copy(document = null, insight = InsightUiState.Hidden) }
            return
        }
        _state.update { it.copy(document = doc) }
        readingStats?.let { stats ->
            viewModelScope.launch {
                stats.secondsLeft(doc.statsKey, progress.observe(documentId))
                    .flowOn(Dispatchers.Default)
                    .collect { left -> _state.update { it.copy(timeLeftSeconds = left) } }
            }
        }
        val opfBytes = openOpfBytes(doc)
        val (bundle, fileSizeBytes) = withContext(Dispatchers.IO) {
            insightMetadataBundle(doc, opfBytes) to File(doc.localPath).length().takeIf { it > 0L }
        }
        _state.update { it.copy(metadata = bundle, fileSizeBytes = fileSizeBytes) }

        // Both are fetched in the background at start, so they may arrive after the page opened.
        combine(ai.config, ai.preferences, insightAttempts) { config, preferences, attempt ->
            (config?.configured == true && preferences?.aiEnabled == true) to attempt
        }.distinctUntilChanged().collectLatest { (enabled, _) ->
            if (enabled) loadInsight(doc, bundle) else _state.update { it.copy(insight = InsightUiState.Hidden) }
        }
    }

    private suspend fun loadInsight(doc: Document, bundle: MetadataBundle) {
        val ident = doc.aiIdentity()
        val cached = runCatching { ai.getCachedInsight(ident) }.getOrNull()
        if (cached != null) {
            _state.update {
                it.copy(insight = InsightUiState.Loaded(cached.payload, cached.sources))
            }
            return
        }

        _state.update { it.copy(insight = InsightUiState.Loading) }
        runCatching { ai.lookupInsight(ident, bundle) }
            .onSuccess { resp ->
                _state.update {
                    it.copy(insight = InsightUiState.Loaded(resp.payload, resp.sources))
                }
            }
            .onFailure { e ->
                if (e is CancellationException) throw e
                val msg = insightErrorMessage(e)
                _state.update { it.copy(insight = InsightUiState.Error(msg)) }
            }
    }

    /** Ask for the insight again, after a failure or once its stored copy is gone. */
    fun retry() {
        val insight = _state.value.insight
        if (insight == InsightUiState.Loading || insight == InsightUiState.Hidden) return
        _state.update { it.copy(insight = InsightUiState.Loading) }
        insightAttempts.update { it + 1 }
    }

    fun improveDetails() {
        val current = _state.value.details
        if (!current.available || current.improving || current.coverSheet != null) return
        _state.update { it.copy(details = it.details.copy(improving = true, outcome = emptyList())) }
        viewModelScope.launch {
            val proposal = try {
                details.propose(documentId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                finishImproving(tidyErrorMessage(e))
                return@launch
            }
            try {
                val state = _state.value
                val doc = proposal.document
                val stored = state.details.stored
                val fields = changedFields(doc, state.metadata, stored, proposal.answer.book)
                val base = state.metadata ?: MetadataBundle(title = doc.title, author = doc.author)
                val previous = stored?.takeUnless { it.useOriginal }?.let { foundMetadata(base, doc, it) } ?: base
                val incoming = foundMetadata(base, doc, BookDetails(proposal.answer, null, false))
                val changedFacts = incoming.copy(description = null) != previous.copy(description = null)
                if (fields.isEmpty() && !changedFacts) {
                    details.dismiss(proposal)
                } else if (!details.applyMetadata(proposal)) {
                    finishImproving()
                    return@launch
                }
                val status = when {
                    fields.isNotEmpty() -> uiText(R.string.details_updated, fieldList(fields))
                    changedFacts -> uiText(R.string.details_metadata_saved)
                    else -> uiText(R.string.details_nothing_to_tidy)
                }
                finishImproving(status, proposal.answer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                finishImproving(tidyErrorMessage(e))
            } finally {
                details.close(proposal)
            }
        }
    }

    private fun finishImproving(status: UiText? = null, answer: DetailsResponse? = null) {
        val legacy = answer?.takeIf {
            ai.config.value?.coverChoiceSupported != true && legacyCoverChoice(it) != null
        }
        _state.update { it.copy(details = it.details.copy(
            improving = false,
            outcome = listOfNotNull(status),
            legacyCover = legacy ?: it.details.legacyCover,
        )) }
    }

    fun openCoverSheet() {
        val current = _state.value.details
        if (current.improving || current.coverSheet != null || !current.available) return
        val sheet = coverSheet(current) ?: return
        _state.update { it.copy(details = it.details.copy(coverSheet = sheet)) }
    }

    private fun coverSheet(current: DetailsUiState): CoverSheetState? {
        val config = ai.config.value
        if (config?.coverChoiceSupported == true) {
            val options = listOfNotNull(
                COVER_KEEP, COVER_FIND, COVER_DRAW, COVER_PAINT.takeIf { config.coverPaintingSupported },
            )
            return CoverSheetState(
                options,
                canRegenerate = config.coverRegenerationSupported,
                currentIsIllustrated = current.shown?.let { it.coverPath != null && it.response.cover.painted } == true,
            )
        }
        val answer = current.legacyCover ?: return null
        val choice = legacyCoverChoice(answer) ?: return null
        return CoverSheetState(listOf(COVER_KEEP, choice), legacy = answer)
    }

    private fun legacyCoverChoice(answer: DetailsResponse): String? {
        val cover = answer.cover.takeIf { it.url != null } ?: return null
        return when {
            cover.source == ORIGIN_OPEN_LIBRARY -> COVER_FIND
            cover.generated && !cover.painted -> COVER_DRAW
            else -> null
        }
    }

    fun chooseCover(choice: String) {
        val sheet = _state.value.details.coverSheet ?: return
        if (sheet.saving || choice !in sheet.options || choice == sheet.choice) return
        coverJob?.cancel()
        updateCover {
            it.copy(choice = choice, candidate = null, loading = false, error = null)
        }
        if (choice == COVER_FIND || choice == COVER_DRAW) loadCover()
    }

    fun loadCover() {
        val sheet = _state.value.details.coverSheet ?: return
        if (sheet.choice == COVER_KEEP || sheet.loading || sheet.saving) return
        val painting = sheet.choice == COVER_PAINT
        val requestId = if (painting && sheet.canRegenerate) {
            sheet.artRequestId ?: UUID.randomUUID().toString()
        } else null
        updateCover {
            it.copy(loading = true, error = null, artRequestId = requestId ?: it.artRequestId)
        }
        coverJob = viewModelScope.launch {
            try {
                var candidate = details.previewCover(documentId, sheet.choice, sheet.legacy, requestId)
                var checks = 0
                while (painting && candidate.painting && checks < 18) {
                    updateCover { it.copy(waitingForArt = true) }
                    delay(8_000)
                    candidate = details.previewCover(documentId, sheet.choice, artRequestId = requestId)
                    checks++
                }
                val error = when {
                    candidate.path != null -> null
                    candidate.painting -> uiText(R.string.details_cover_still_generating)
                    candidate.artError == "budget" -> uiText(R.string.details_cover_budget)
                    candidate.artError == "busy" -> uiText(R.string.details_busy)
                    candidate.artError == "unavailable" -> uiText(R.string.details_cover_unavailable)
                    sheet.choice == COVER_FIND -> uiText(R.string.details_cover_no_catalog)
                    painting -> uiText(R.string.details_cover_generation_failed)
                    else -> uiText(R.string.details_cover_load_failed)
                }
                updateCover {
                    it.copy(
                        candidate = candidate.takeIf { it.path != null } ?: it.candidate,
                        loading = false,
                        error = error,
                        waitingForArt = if (painting) candidate.painting else it.waitingForArt,
                        artRequestId = if (painting) requestId.takeIf { candidate.painting } else it.artRequestId,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = when {
                    e is AiHttpException && e.code == 429 -> R.string.details_busy
                    painting && e is AiHttpException && e.detail == "cover_art_unavailable" ->
                        R.string.details_cover_unavailable
                    painting -> R.string.details_cover_generation_failed
                    else -> R.string.details_cover_load_failed
                }
                // A network failure may have happened after the server accepted the request.
                updateCover { it.copy(loading = false, error = uiText(error)) }
            }
        }
    }

    fun closeCoverSheet() {
        if (_state.value.details.coverSheet?.saving == true) return
        coverJob?.cancel()
        _state.update { it.copy(details = it.details.copy(coverSheet = null)) }
    }

    fun saveCover() {
        val sheet = _state.value.details.coverSheet ?: return
        val candidate = sheet.candidate ?: return
        if (!sheet.canSave) return
        updateCover { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val saved = try {
                details.saveCover(candidate)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (saved) {
                _state.update { it.copy(details = it.details.copy(
                    coverSheet = null,
                    outcome = listOf(uiText(R.string.details_new_cover)),
                )) }
            } else {
                updateCover { it.copy(saving = false, error = uiText(R.string.details_cover_save_failed)) }
            }
        }
    }

    fun useOriginalDetails(useOriginal: Boolean) {
        viewModelScope.launch { details.setUseOriginal(documentId, useOriginal) }
    }

    private fun updateCover(change: (CoverSheetState) -> CoverSheetState) = _state.update { state ->
        state.details.coverSheet?.let { state.copy(details = state.details.copy(coverSheet = change(it))) } ?: state
    }

}

/** What the book shows for each field group now, as [DETAILS_FIELDS] names them. */
private fun shownFields(own: Document, metadata: MetadataBundle?, stored: BookDetails?): Map<String, String> {
    val found = stored?.takeUnless { it.useOriginal }
    val shown = own.shownWith(found)
    return mapOf(
        FIELD_TITLE to shown.title,
        FIELD_AUTHORS to (shown.author?.takeIf { it.isNotBlank() } ?: metadata?.author).orEmpty(),
        FIELD_SERIES to seriesText(shown.seriesName ?: metadata?.seriesName, shown.seriesIndex ?: metadata?.seriesIndex),
        FIELD_DESCRIPTION to (found?.let { foundMetadata(metadata, own, it).description } ?: metadata?.description).orEmpty(),
    )
}

/**
 * The fields whose [proposed] value differs from what the book shows now. A field proposed
 * empty is left out: a found answer never empties a field, the book's own value shows instead.
 */
private fun changedFields(own: Document, metadata: MetadataBundle?, stored: BookDetails?, proposed: DetailsBook): List<String> {
    val now = shownFields(own, metadata, stored)
    val found = stored?.takeUnless { it.useOriginal }
    val ownDescription = found == null || !usesFoundDescription(found)
    val next = mapOf(
        FIELD_TITLE to proposed.title,
        FIELD_AUTHORS to proposed.authors.joinToString(", "),
        FIELD_SERIES to seriesText(proposed.seriesName, proposed.seriesIndex),
        FIELD_DESCRIPTION to proposed.description.orEmpty(),
    )
    return DETAILS_FIELDS.filter { field ->
        val html = field == FIELD_DESCRIPTION && ownDescription
        val current = now.getValue(field)
        val shownText = if (html) plainText(current) else current
        val proposedText = next.getValue(field)
        proposedText.isNotBlank() && shownText.collapse() != proposedText.collapse()
    }
}

private fun seriesText(name: String?, index: Double?): String {
    val series = name?.takeIf { it.isNotBlank() } ?: return ""
    val position = index?.takeIf { it.isFinite() }?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() }
    return listOfNotNull(series, position).joinToString(" · ")
}

private fun plainText(raw: String): String =
    if (Regex("<[a-zA-Z/!]").containsMatchIn(raw)) HtmlCompat.fromHtml(raw, HtmlCompat.FROM_HTML_MODE_LEGACY).toString() else raw

private fun String.collapse() = trim().replace(Regex("\\s+"), " ")

/** The changed fields, as a sentence lists them: "title and series". */
private fun fieldList(fields: List<String>): UiText {
    val names = fields.map {
        uiText(
            when (it) {
                FIELD_TITLE -> R.string.details_changed_title
                FIELD_AUTHORS -> R.string.details_changed_authors
                FIELD_SERIES -> R.string.details_changed_series
                else -> R.string.details_changed_description
            },
        )
    }
    return when (names.size) {
        1 -> names[0]
        2 -> uiText(R.string.details_list_two, names[0], names[1])
        3 -> uiText(R.string.details_list_three, names[0], names[1], names[2])
        else -> uiText(R.string.details_list_four, names[0], names[1], names[2], names[3])
    }
}

/** Why "Improve details" did not work, in the reader's words. */
internal fun tidyErrorMessage(e: Throwable): UiText = when {
    e is AiQuotaException -> quotaMessage(e.info)
    e is AiHttpException && e.code == 429 && e.detail == "details_rate_limited" -> uiText(R.string.details_busy)
    e is AiHttpException && e.code == 429 -> uiText(R.string.details_allowance_used)
    e is AiHttpException && e.code == 409 -> uiText(R.string.details_ai_not_available)
    e is AiHttpException && (e.code == 404 || e.code == 503) -> uiText(R.string.details_not_offered)
    e is SocketTimeoutException || e is InterruptedIOException ->
        uiText(R.string.bookdetail_the_server_took_too_long_to_answer)
    e is IOException -> uiText(R.string.bookdetail_couldn_t_reach_the_server_check_the)
    else -> uiText(R.string.details_couldn_t_tidy)
}

/**
 * Metadata sent with an insight lookup. The OPF wins where it has a value,
 * but when it names no author (no `dc:creator`) the library row's author is
 * used: that one can come from the OPDS feed or a library restore, so it may
 * know what the EPUB does not, and the server's retrieval searches (Open
 * Library among them) query by title and author. A blank library author
 * counts as none, so the request never carries an empty one.
 */
internal fun insightMetadataBundle(doc: Document, opfBytes: ByteArray?): MetadataBundle {
    val libraryAuthor = doc.author?.takeIf { it.isNotBlank() }
    if (opfBytes == null) return MetadataBundle(title = doc.title, author = libraryAuthor)
    val opf = OpfMetadataExtractor.extract(opfBytes, fallbackTitle = doc.title)
    return if (opf.author == null) opf.copy(author = libraryAuthor) else opf
}
