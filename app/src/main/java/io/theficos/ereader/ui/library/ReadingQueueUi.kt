package io.theficos.ereader.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.theficos.ereader.core.metadata.OfflineChapter
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.queue.*
import io.theficos.ereader.ui.components.CoverImage
import io.theficos.ereader.ui.components.SectionLabel
import io.theficos.quire.R

@Composable
internal fun queueStatusText(item: QueueItem, state: QueueState? = null): String {
    val paused = state?.paused == true
    return when (item.status) {
        QueueStatus.AWAITING_IMPORT -> stringResource(R.string.queue_awaiting_import)
        QueueStatus.READY -> stringResource(R.string.queue_ui_ready)
        QueueStatus.CHOOSE -> stringResource(R.string.queue_ui_choose)
        QueueStatus.FAILED -> stringResource(if (item.protectedEpub) R.string.queue_protected_epub else R.string.queue_ui_failed)
        QueueStatus.UNAVAILABLE -> stringResource(R.string.queue_ui_unavailable)
        else -> when {
            paused -> stringResource(R.string.queue_ui_paused)
            item.status == QueueStatus.SEARCHING -> stringResource(R.string.queue_ui_searching)
            item.status == QueueStatus.DOWNLOADING -> item.progress?.let { stringResource(R.string.queue_ui_percent, it) }
                ?: stringResource(R.string.queue_ui_downloading)
            item.status == QueueStatus.WAITING -> stringResource(R.string.queue_ui_waiting)
            state?.wifiOnly == true -> stringResource(R.string.queue_ui_waiting_wifi)
            else -> stringResource(R.string.queue_ui_queued)
        }
    }
}

@Composable
private fun queueTitle(item: QueueItem, book: Document?) = book?.title
    ?: item.title.takeIf(String::isNotBlank)
    ?: stringResource(R.string.plan_missing, item.hash.orEmpty().take(10))

@Composable
private fun QueueBook(
    item: QueueItem,
    book: Document?,
    state: QueueState,
    compact: Boolean,
    missing: Boolean = false,
) {
    val title = queueTitle(item, book)
    val localPath = book?.localPath
    var noFile by remember(localPath) { mutableStateOf(false) }
    LaunchedEffect(localPath) {
        if (localPath != null) {
            noFile = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                !java.io.File(localPath).isFile
            }
        }
    }
    val author = book?.author ?: item.author
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CoverImage(
            source = book?.coverPath, title = title, author = author,
            modifier = Modifier.width(if (compact) 48.dp else 60.dp).aspectRatio(2f / 3f).clearAndSetSemantics { },
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            if (!compact) {
                author?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                item.edition?.let { Text(stringResource(R.string.queue_ui_from_catalog, it.catalogName),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Text(
                if (missing || noFile) stringResource(R.string.plan_need_file) else queueStatusText(item, state),
                style = MaterialTheme.typography.labelMedium,
                color = if (missing || item.status == QueueStatus.FAILED) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
            )
            if (!state.paused && (item.status == QueueStatus.DOWNLOADING || item.status == QueueStatus.SEARCHING)) {
                if (item.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { item.progress / 100f }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun NextReadsShelf(
    state: QueueState,
    books: List<LibraryRow>,
    onPlan: () -> Unit,
    onOpen: (Long) -> Unit,
) {
    val editions = remember(books) { books.associateBy { it.document.identity.contentHash } }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.queue_ui_next), Modifier.weight(1f))
            TextButton(onClick = onPlan) { Text(stringResource(R.string.queue_ui_title)) }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(state.items, key = { it.id }) { item ->
                val book = item.hash?.let { editions[it]?.shown }
                Surface(
                    modifier = Modifier.width(206.dp).clickable {
                        if (book != null && item.status == QueueStatus.READY) onOpen(book.id) else onPlan()
                    },
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Box(Modifier.padding(8.dp)) { QueueBook(item, book, state, compact = true) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReadingQueueRow(
    item: QueueItem,
    book: Document?,
    state: QueueState,
    store: QueueStore,
    result: OfflineChapter?,
    onOpen: (Long) -> Unit,
    onSearchCatalog: (String) -> Unit,
    onImport: () -> Unit,
    onInsights: () -> Unit,
    onFirst: () -> Unit,
    sourceBook: Document? = null,
    onSourceBook: (Long) -> Unit = {},
) {
    val missing = item.status == QueueStatus.READY && book == null
    val needsHelp = missing || item.status == QueueStatus.UNAVAILABLE || item.status == QueueStatus.FAILED
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        QueueBook(item, book, state, compact = false, missing = missing)
        if (!missing && result != null) {
            Text(stringResource(when (result) {
                OfflineChapter.READY -> R.string.plan_ready
                OfflineChapter.MISSING -> R.string.plan_need_file
                OfflineChapter.POSITION -> R.string.plan_position
                OfflineChapter.DAMAGED -> R.string.plan_damaged
                OfflineChapter.PARTIAL -> R.string.plan_partial
            }))
        }
        if (item.status == QueueStatus.CHOOSE) {
            item.candidates.forEach { edition ->
                OutlinedButton(onClick = { store.choose(item.id, edition) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(edition.title)
                        Text(listOfNotNull(edition.author, edition.language, edition.catalogName).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (item.status == QueueStatus.UNAVAILABLE && !state.paused) {
            Text(stringResource(R.string.queue_ui_retry_hint), style = MaterialTheme.typography.bodySmall)
        }
        if (item.status == QueueStatus.AWAITING_IMPORT) {
            Text(stringResource(R.string.queue_import_hint), style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilledTonalButton(onClick = onImport) { Text(stringResource(R.string.common_import_epub)) }
                TextButton(onClick = { store.retry(item.id) }) { Text(stringResource(R.string.queue_resume_catalog)) }
            }
        }
        var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (book != null && item.status == QueueStatus.READY) {
                FilledTonalButton(onClick = { onOpen(book.id) }) { Text(stringResource(R.string.common_open_in_reader)) }
            }
            if (!missing && (needsHelp || item.status == QueueStatus.WAITING || item.status == QueueStatus.CHOOSE)) {
                TextButton(enabled = !state.paused, onClick = { store.retry(item.id) }) {
                    Text(stringResource(if (item.status == QueueStatus.CHOOSE) R.string.queue_ui_check_again else R.string.common_retry))
                }
            }
            if (needsHelp || item.status == QueueStatus.CHOOSE) {
                TextButton(onClick = { onSearchCatalog(item.title) }) { Text(stringResource(R.string.queue_ui_search)) }
                TextButton(onClick = onImport) { Text(stringResource(R.string.common_import_epub)) }
            }
            if (item.status != QueueStatus.READY && item.title.isNotBlank()) {
                var storesOpen by rememberSaveable(item.id) { mutableStateOf(false) }
                TextButton(onClick = { storesOpen = true }) { Text(stringResource(R.string.book_stores_action)) }
                if (storesOpen) BookStoreDialog(item, onImport, onDismiss = { storesOpen = false }) { isbns ->
                    store.awaitImport(item.id, isbns)
                    storesOpen = false
                }
            }
            if (item.source == QueueSource.INSIGHTS || !item.rationale.isNullOrBlank() || sourceBook != null) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(stringResource(if (expanded) R.string.common_show_less else R.string.queue_ui_rationale))
                }
            }
            if (item.id != state.items.firstOrNull()?.id) {
                TextButton(onClick = onFirst) { Text(stringResource(R.string.plan_first)) }
            }
            TextButton(onClick = { store.remove(item.id) }) { Text(stringResource(R.string.plan_remove)) }
        }
        if (expanded) {
            item.rationale?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (item.source == QueueSource.INSIGHTS) {
                TextButton(onClick = onInsights) { Text(stringResource(R.string.common_library_insights)) }
            } else if (sourceBook != null) {
                TextButton(onClick = { onSourceBook(sourceBook.id) }) {
                    Text(stringResource(R.string.queue_ui_from_book, sourceBook.title))
                }
            }
        }
    }
    HorizontalDivider()
}
