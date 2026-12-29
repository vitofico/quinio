package io.theficos.ereader.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.ai.BookRecDto
import io.theficos.ereader.data.ai.ReaderProfileResponseDto
import io.theficos.ereader.queue.QueueSource
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.taste.TastePick
import io.theficos.ereader.ui.components.StatusText
import io.theficos.ereader.ui.localServerTime
import io.theficos.ereader.ui.relativeFromNow
import io.theficos.ereader.ui.relativeServerTime
import io.theficos.ereader.ui.themeLabel
import io.theficos.quire.R
import java.util.Locale

@Composable
internal fun LibraryInsightsScreen(
    queueStore: QueueStore,
    books: List<Document>,
    picks: List<TastePick> = emptyList(),
    onOpenQueue: () -> Unit,
    viewModel: LibraryInsightsViewModel,
    onShowDetails: (Long) -> Unit,
    onOpenBook: (DocumentIdentity) -> Unit,
    onOpenWeb: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    LaunchedEffect(viewModel) { viewModel.reload() }
    val state by viewModel.state.collectAsState()
    // Personalize existing candidates on device without sending inferred scores to the model.
    val ranked = remember(state, picks) {
        val loaded = state as? LibraryInsightsUiState.Loaded
        if (loaded == null || picks.isEmpty()) state else {
            val ranks = picks.mapIndexed { i, pick -> pick.book.identity.contentHash to i }.toMap()
            val payload = loaded.profile.payload
            val ordered = payload.inLibraryRecommendations.sortedBy { ranks[it.identity?.contentHash] ?: Int.MAX_VALUE }
            loaded.copy(profile = loaded.profile.copy(payload = payload.copy(inLibraryRecommendations = ordered)))
        }
    }
    LibraryInsightsScreenContent(
        state = ranked,
        queue = recommendationQueue(queueStore, books, onOpenQueue),
        picks = picks,
        onShowDetails = onShowDetails,
        onOpenBook = onOpenBook,
        onOpenWeb = onOpenWeb,
        onOpenSettings = onOpenSettings,
        onRefresh = { viewModel.refresh() },
        onRetry = viewModel::reload,
        onDismissNotice = viewModel::dismissNotice,
    )
}

/**
 * Stateless overload — drives the screen straight off a [LibraryInsightsUiState]
 * value so unit/UI tests can render any state without constructing a real
 * [LibraryInsightsViewModel] (whose deps include AiRepository, LibraryClient,
 * ProgressDao, …). Production wiring goes through the VM-flavored
 * `LibraryInsightsScreen` above.
 */
@Composable
internal fun LibraryInsightsScreenContent(
    queue: RecommendationQueue? = null,
    picks: List<TastePick> = emptyList(),
    state: LibraryInsightsUiState,
    onShowDetails: (Long) -> Unit,
    onOpenBook: (DocumentIdentity) -> Unit,
    onOpenWeb: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit = onRefresh,
    onDismissNotice: () -> Unit = {},
) {
    // Keep local recommendations usable independently of the AI account and network.
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Text(stringResource(R.string.taste_picks_header), style = MaterialTheme.typography.titleMedium) }
        if (picks.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.profile_no_picks),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(picks.take(3), key = { "pick:${it.book.id}" }) { pick ->
            val reason = stringResource(
                if (pick.sameAuthor) R.string.taste_pick_author else R.string.taste_pick_subject,
                pick.basedOn.title,
            )
            OutlinedCard(onClick = { onShowDetails(pick.book.id) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(pick.book.title, style = MaterialTheme.typography.titleMedium)
                    pick.book.author?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Text(reason, style = MaterialTheme.typography.bodySmall)
                    if (queue != null) {
                        RecommendationQueueButton(
                            Recommendation(
                                pick.book.title, pick.book.author, QueueSource.BOOK_INSIGHTS,
                                reason, pick.book, pick.basedOn.identity.contentHash,
                            ),
                            queue,
                        )
                    }
                }
            }
        }
        item { Text(stringResource(R.string.common_library_insights), style = MaterialTheme.typography.titleMedium) }
        when (state) {
            is LibraryInsightsUiState.Disabled -> item { DisabledScreen(state, onOpenSettings) }
            is LibraryInsightsUiState.Empty -> emptyProfile(state, onRefresh)
            is LibraryInsightsUiState.Loading -> item { LoadingScreen(state) }
            is LibraryInsightsUiState.Loaded -> loadedProfile(queue, state, onRefresh, onDismissNotice, onOpenBook, onOpenWeb)
            is LibraryInsightsUiState.Error -> item { ErrorScreen(state, onRetry) }
        }
    }
}

// --------------------------------------------------------------------------
// Disabled
// --------------------------------------------------------------------------

@Composable
private fun DisabledScreen(
    state: LibraryInsightsUiState.Disabled,
    onOpenSettings: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(state.message.asString(), style = MaterialTheme.typography.bodyLarge)
                TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.common_open_ai_settings)) }
            }
        }
    }
}

// --------------------------------------------------------------------------
// Empty
// --------------------------------------------------------------------------

private fun LazyListScope.emptyProfile(
    state: LibraryInsightsUiState.Empty,
    onGenerate: () -> Unit,
) {
    item {
        Text(stringResource(R.string.library_generate_your_reader_profile), style = MaterialTheme.typography.headlineSmall)
    }
    item {
        val host = state.configHostLabel.ifBlank { stringResource(R.string.common_your_ai_host) }
        val model = state.modelId.ifBlank { stringResource(R.string.common_the_configured_model) }
        Text(
            stringResource(R.string.library_we_ll_send_a_summary_of_your, host, model),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    item {
        val preview = state.statsPreview
        Card(
            modifier = Modifier.fillMaxWidth(),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.common_we_ll_consider), style = MaterialTheme.typography.titleMedium)
                DisclosureBullet(pluralStringResource(R.plurals.library_books_in_your_library, preview?.totalBooks ?: 0, preview?.totalBooks?.toString() ?: "—"))
                DisclosureBullet(pluralStringResource(R.plurals.common_finished, preview?.finished ?: 0, preview?.finished?.toString() ?: "—"))
                DisclosureBullet(stringResource(R.string.common_in_progress, preview?.inProgress?.toString() ?: "—"))
                val authors = preview?.topAuthors?.takeIf { it.isNotEmpty() }?.joinToString(" · ")
                DisclosureBullet(stringResource(R.string.common_top_authors, authors ?: "—"))
            }
        }
    }
    item {
        OutlinedButton(onClick = onGenerate) { Text(stringResource(R.string.common_generate_insights)) }
    }
}

@Composable
private fun DisclosureBullet(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("• ", style = MaterialTheme.typography.bodyMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

// --------------------------------------------------------------------------
// Loading
// --------------------------------------------------------------------------

@Composable
private fun LoadingScreen(state: LibraryInsightsUiState.Loading) {
    val label = when (state) {
        LibraryInsightsUiState.Loading.PreflightSyncing -> stringResource(R.string.common_syncing_your_library)
        LibraryInsightsUiState.Loading.Generating -> stringResource(R.string.library_generating_your_profile_30s)
    }
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(16.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// --------------------------------------------------------------------------
// Loaded
// --------------------------------------------------------------------------

private fun LazyListScope.loadedProfile(
    queue: RecommendationQueue?,
    loaded: LibraryInsightsUiState.Loaded,
    onRefresh: () -> Unit,
    onDismissNotice: () -> Unit,
    onOpenBook: (DocumentIdentity) -> Unit,
    onOpenWeb: (String) -> Unit,
) {
    if (loaded.refreshing) {
        item {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
    item { HeaderRow(loaded = loaded, onRefresh = onRefresh) }
    loaded.notice?.let { notice -> item { RefreshNotice(notice, onDismissNotice) } }
    if (loaded.stale) {
        item {
            Text(
                stringResource(R.string.library_profile_may_be_out_of_date),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (loaded.preflightFailed) {
        item {
            Text(
                stringResource(R.string.library_latest_changes_could_not_sync_recommendations_may),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    item { ReadingStatsCard(loaded.profile) }
    item { CoverageMeter(loaded.profile) }
    loaded.profile.payload.narrative?.takeIf { it.isNotBlank() }?.let { narrative ->
        item { NarrativeCard(narrative, loaded.languageNote) }
    }
    val profile = loaded.profile.payload
    for ((label, recommendations) in listOf(
        R.string.common_from_your_library to profile.inLibraryRecommendations,
        R.string.common_discovery to profile.discoveryRecommendations,
        R.string.common_suggested_by_ai to profile.aiSuggestedRecommendations,
    )) {
        if (recommendations.isEmpty()) continue
        item { Text(stringResource(label), style = MaterialTheme.typography.titleMedium) }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(recommendations) { rec ->
                    BookRecCard(
                        rec = rec,
                        queue = queue,
                        onOpenBook = onOpenBook,
                        onOpenWeb = onOpenWeb,
                    )
                }
            }
        }
    }
    item { FooterAttribution(loaded.profile) }
}

@Composable
private fun HeaderRow(
    loaded: LibraryInsightsUiState.Loaded,
    onRefresh: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.library_last_generated, relativeServerTime(loaded.profile.generatedAt) ?: loaded.profile.generatedAt, loaded.profile.modelId),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRefresh, enabled = !loaded.refreshing) { Text(stringResource(R.string.common_refresh)) }
        }
        loaded.refreshedAt?.let {
            Text(
                stringResource(R.string.common_profile_refreshed, relativeFromNow(it)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Why a refresh changed nothing, above the profile it left in place. */
@Composable
private fun RefreshNotice(notice: LibraryInsightsUiState.Error, onDismiss: () -> Unit) {
    val (title, body) = errorText(notice)
    Row(verticalAlignment = Alignment.CenterVertically) {
        StatusText("$title\n$body", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, stringResource(R.string.batch_close)) }
    }
}

@Composable
private fun ReadingStatsCard(profile: ReaderProfileResponseDto) {
    val stats = profile.payload.stats
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.common_your_reading), style = MaterialTheme.typography.titleMedium)
            StatRow(stringResource(R.string.common_books_2), stats.totalBooks.toString())
            StatRow(stringResource(R.string.common_finished_2), stats.finishedCount.toString())
            StatRow(stringResource(R.string.common_in_progress_2), stats.inProgressCount.toString())
            StatRow(stringResource(R.string.common_abandoned), stats.abandonedCount.toString())
            val authors = stats.mostReadAuthors.take(5).joinToString(" · ") { it.name }
            if (authors.isNotBlank()) {
                Text(
                    stringResource(R.string.common_top_authors, authors),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val themes = stats.finishRateByTheme.entries
                .sortedByDescending { it.value }
                .take(5)
                .map { themeLabel(it.key) }
                .joinToString(" · ")
            if (themes.isNotBlank()) {
                Text(
                    stringResource(R.string.common_top_themes, themes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CoverageMeter(profile: ReaderProfileResponseDto) {
    val with = profile.payload.stats.booksWithThemesCount
    val total = profile.payload.stats.totalBooks.coerceAtLeast(1)
    val fraction = (with.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            pluralStringResource(R.plurals.library_themes_available_for_of_books, profile.payload.stats.totalBooks, with, profile.payload.stats.totalBooks),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NarrativeCard(text: String, languageNote: LibraryInsightsUiState.LanguageNote?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.common_about_your_reading), style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (languageNote != null) {
                val locale = LocalConfiguration.current.locales[0]
                Text(
                    stringResource(
                        R.string.library_profile_written_in_another_language,
                        Locale.forLanguageTag(languageNote.written).getDisplayLanguage(locale),
                        Locale.forLanguageTag(languageNote.wanted).getDisplayLanguage(locale),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun BookRecCard(
    queue: RecommendationQueue?,
    rec: BookRecDto,
    onOpenBook: (DocumentIdentity) -> Unit,
    onOpenWeb: (String) -> Unit,
) {
    var expanded by remember(rec) { mutableStateOf(false) }
    val expansion = stringResource(if (expanded) R.string.notebook_expanded else R.string.notebook_collapsed)
    val toggle = stringResource(if (expanded) R.string.common_show_less else R.string.common_show)
    Card(
        modifier = Modifier.width(220.dp).semantics {
            stateDescription = expansion
            // Only names what the card's own click does.
            onClick(label = toggle, action = null)
        },
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        onClick = { expanded = !expanded },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    rec.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.rotate(if (expanded) 0f else -90f))
            }
            Text(
                rec.author,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                rec.rationale,
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (queue != null) {
                RecommendationQueueButton(rec.recommendation(queue.books), queue)
            }
            if (expanded) {
                when {
                    rec.sourceType == "in_library" && rec.identity != null -> {
                        OutlinedButton(
                            onClick = { onOpenBook(rec.identity!!) },
                        ) { Text(stringResource(R.string.common_open_in_library)) }
                    }
                    rec.sourceType == "discovery_openlibrary" &&
                        rec.sourceUrl?.startsWith("https://") == true -> {
                        OutlinedButton(onClick = { onOpenWeb(rec.sourceUrl!!) }) {
                            Icon(
                                Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.width(16.dp).height(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.common_open_in_browser))
                        }
                        Text(
                            extractHost(rec.sourceUrl!!),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun FooterAttribution(profile: ReaderProfileResponseDto) {
    Text(
        stringResource(R.string.common_generated_by, localServerTime(profile.generatedAt), profile.modelId),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// --------------------------------------------------------------------------
// Error
// --------------------------------------------------------------------------

@Composable
private fun errorText(error: LibraryInsightsUiState.Error): Pair<String, String> = when (error) {
    is LibraryInsightsUiState.Error.Network ->
        stringResource(R.string.library_couldn_t_reach_the_server) to error.detail.asString()
    LibraryInsightsUiState.Error.Timeout ->
        stringResource(R.string.library_the_server_took_too_long_to_answer) to stringResource(R.string.library_it_may_still_be_generating_try_again)
    is LibraryInsightsUiState.Error.RateLimit ->
        stringResource(R.string.library_daily_refresh_limit_reached) to stringResource(R.string.common_try_again_tomorrow)
    LibraryInsightsUiState.Error.ModelFailure ->
        stringResource(R.string.library_the_ai_model_returned_an_error) to stringResource(R.string.library_try_refresh_in_a_few_minutes)
    LibraryInsightsUiState.Error.Unknown ->
        stringResource(R.string.common_something_went_wrong) to stringResource(R.string.common_try_again)
}

@Composable
private fun ErrorScreen(
    error: LibraryInsightsUiState.Error,
    onRetry: () -> Unit,
) {
    val (title, body) = errorText(error)
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (error.retryable) {
                TextButton(onClick = onRetry) { Text(stringResource(R.string.common_retry)) }
            }
        }
    }
}

// --------------------------------------------------------------------------
// Helpers
// --------------------------------------------------------------------------

internal fun extractHost(url: String): String {
    val afterScheme = url.substringAfter("://", missingDelimiterValue = url)
    return afterScheme.substringBefore('/')
}
