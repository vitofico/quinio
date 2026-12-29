package io.theficos.ereader.ui.bookdetail

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.theficos.ereader.data.ai.shownWith
import io.theficos.ereader.ui.components.BookDescription
import io.theficos.ereader.ui.components.BookHeader
import io.theficos.ereader.ui.components.QuireCard
import io.theficos.ereader.ui.components.SectionLabel
import io.theficos.ereader.ui.components.StatusText
import io.theficos.ereader.ui.rememberWebLinkOpener
import io.theficos.ereader.ui.stats.formatDuration
import io.theficos.ereader.ui.stats.statsKey
import io.theficos.ereader.ui.taste.BookTaste
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.ui.res.stringResource
import io.theficos.ereader.ui.library.RecommendationQueue
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.ui.library.recommendationQueue
import io.theficos.quire.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookDetailScreen(
    queueStore: QueueStore,
    onOpenQueue: () -> Unit,
    viewModel: BookDetailViewModel,
    onOpenReader: (documentId: Long) -> Unit,
    onInspectInsight: (documentId: Long) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val doc = state.document
    var menuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    val details = state.details
                    val hasInsight = state.insight !is InsightUiState.Hidden
                    // The stored answer, offered even with AI off so found details can always be put away,
                    // but only while switching to or from it changes something the reader can see.
                    val switchable = details.stored?.takeIf { doc != null && differsFromOriginal(doc, state.metadata, it) }
                    if (hasInsight || switchable != null) {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.common_more))
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            if (hasInsight) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.common_inspect_insight)) },
                                    enabled = doc != null,
                                    onClick = {
                                        menuExpanded = false
                                        doc?.let { onInspectInsight(it.id) }
                                    },
                                )
                            }
                            if (switchable != null) {
                                val useFound = switchable.useOriginal &&
                                    (switchable.response.coverSelected || !switchable.hasSelectedCover)
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (useFound) R.string.details_use_found else R.string.details_use_original,
                                            ),
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        viewModel.useOriginalDetails(!useFound)
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        BookDetailContent(
            queue = recommendationQueue(queueStore, emptyList(), onOpenQueue),
            state = state,
            onOpenReader = onOpenReader,
            onRetryInsight = viewModel::retry,
            onImproveDetails = (viewModel::improveDetails).takeIf { state.details.available },
            onChooseCover = (viewModel::openCoverSheet).takeIf {
                state.details.available && (state.details.canChooseCover || state.details.legacyCover != null)
            },
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        )
    }
    val sheet = state.details.coverSheet
    if (sheet != null && doc != null) {
        QuickCoverSheet(
            sheet = sheet,
            shown = doc.shownWith(state.details.shown),
            onChoose = viewModel::chooseCover,
            onLoad = viewModel::loadCover,
            onSave = viewModel::saveCover,
            onClose = viewModel::closeCoverSheet,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BookDetailContent(
    queue: RecommendationQueue,
    state: BookDetailState,
    onOpenReader: ((Long) -> Unit)?,
    onRetryInsight: () -> Unit,
    modifier: Modifier = Modifier,
    onImproveDetails: (() -> Unit)? = null,
    onChooseCover: (() -> Unit)? = null,
) {
    val own = state.document ?: return
    val found = state.details.shown
    // The found details over the book's own, when the reader kept them.
    val document = own.shownWith(found)
    val metadata = found?.takeUnless { it.useOriginal }?.let { foundMetadata(state.metadata, own, it) } ?: state.metadata
    val progress = state.progress
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val dateFormatter = remember(locale) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(ZoneId.systemDefault())
    }
    val formatDate: (Long) -> String = { dateFormatter.format(Instant.ofEpochMilli(it)) }
    val now = System.currentTimeMillis()
    val facts = bookFacts(
        metadata = metadata,
        document = document,
        progress = progress,
        fileSizeBytes = state.fileSizeBytes,
        formatDate = formatDate,
        formatRelative = {
            DateUtils.getRelativeTimeSpanString(it, now, DateUtils.DAY_IN_MILLIS).toString()
        },
        formatSize = { Formatter.formatShortFileSize(context, it) },
        displayLocale = locale,
        origins = found?.response?.origins.orEmpty(),
    )

    Column(modifier = modifier) {
        BookHeader(
            coverSource = document.coverPath,
            title = document.title,
            author = document.author?.takeIf { it.isNotBlank() } ?: metadata?.author,
            series = seriesLine(
                document.seriesName?.takeIf { it.isNotBlank() } ?: metadata?.seriesName,
                document.seriesIndex ?: metadata?.seriesIndex,
            )?.asString(),
            notes = found?.let { headerNotes(own, it) }.orEmpty().map { stringResource(it) },
        )

        if (onImproveDetails != null || onChooseCover != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onImproveDetails != null) {
                    TextButton(onClick = onImproveDetails, enabled = !state.details.improving) {
                        Text(stringResource(R.string.details_improve))
                    }
                }
                if (onChooseCover != null) {
                    TextButton(onClick = onChooseCover, enabled = !state.details.improving) {
                        Text(stringResource(R.string.details_choose_cover))
                    }
                }
            }
        }

        if (state.details.improving) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                StatusText(stringResource(R.string.details_improving), style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current)
            }
        }
        if (state.details.outcome.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            StatusText(
                text = state.details.outcome.map { it.asString() }.joinToString(" "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(16.dp))
        if (progress != null && progress.percent > 0 &&
            progress.finishedAt == null && progress.abandonedAt == null
        ) {
            LinearProgressIndicator(
                progress = { progress.percent.toFloat() },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(6.dp))
        }
        Text(
            text = readingStatus(progress, formatDate).asString(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.timeLeftSeconds?.takeIf { progress != null && progress.percent > 0 }?.let { left ->
            Text(
                text = stringResource(R.string.stats_time_left, formatDuration(left, locale, rough = true)),
                modifier = Modifier.semantics {
                    contentDescription = context.getString(R.string.stats_time_left, formatDuration(left, locale, wide = true, rough = true))
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (onOpenReader != null) {
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { onOpenReader(document.id) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                val label = when {
                    progress?.finishedAt != null -> stringResource(R.string.book_open)
                    progress?.abandonedAt != null || (progress?.percent ?: 0.0) > 0 -> stringResource(R.string.common_continue_reading)
                    else -> stringResource(R.string.book_start)
                }
                Text(label)
            }
        }

        BookTaste(document.statsKey)

        if (!metadata?.description.isNullOrBlank()) {
            Spacer(Modifier.height(24.dp))
            val foundDescription = found != null && usesFoundDescription(found)
            if (foundDescription) {
                found?.response?.origins?.get("description")?.let(::originNote)?.let { note ->
                    Text(
                        text = stringResource(note),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
            BookDescription(metadata?.description, plainText = foundDescription)
        }

        found?.let(::openLibraryLink)?.let { link ->
            val openLink = rememberWebLinkOpener()
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { openLink(link) }) {
                Text(stringResource(R.string.details_view_on_open_library))
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionLabel(stringResource(R.string.common_details))
        Spacer(Modifier.height(8.dp))
        QuireCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                facts.forEach { fact ->
                    Row(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                        Text(
                            text = stringResource(fact.label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(96.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = fact.value,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = if (fact.label == R.string.book_subjects) 3 else Int.MAX_VALUE,
                                overflow = TextOverflow.Ellipsis,
                            )
                            fact.note?.let { note ->
                                Text(
                                    text = stringResource(note),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.insight !is InsightUiState.Hidden) {
            Spacer(Modifier.height(24.dp))
            SectionLabel(stringResource(R.string.common_ai_insights))
            Spacer(Modifier.height(8.dp))
            InsightSection(
                state.insight,
                onRetry = onRetryInsight,
                origin = InsightOrigin(queue, document.title, document.author, document.identity.contentHash),
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookDetailSheet(
    queueStore: QueueStore,
    onOpenQueue: () -> Unit,
    viewModel: BookDetailViewModel,
    onDismiss: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
        ) {
            BookDetailContent(
                queue = recommendationQueue(queueStore, emptyList(), onOpenQueue),
                state = state, onOpenReader = null, onRetryInsight = viewModel::retry,
            )
        }
    }
}
