package io.theficos.ereader.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.theficos.ereader.core.metadata.OfflineChapter
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.queue.*
import io.theficos.ereader.ui.components.CoverImage
import io.theficos.quire.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    needsFile: Boolean,
) {
    val title = queueTitle(item, book)
    val author = book?.author ?: item.author
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CoverImage(
            source = book?.coverPath, title = title, author = author,
            modifier = Modifier.width(60.dp).aspectRatio(2f / 3f), contentDescription = null,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            author?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            item.edition?.let {
                Text(stringResource(R.string.queue_ui_from_catalog, it.catalogName),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                if (needsFile) stringResource(R.string.plan_need_file) else queueStatusText(item, state),
                style = MaterialTheme.typography.labelMedium,
                color = if (needsFile || item.status == QueueStatus.FAILED) MaterialTheme.colorScheme.error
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
    onRemove: () -> Unit,
    sourceBook: Document? = null,
    onSourceBook: (Long) -> Unit = {},
) {
    // Asked again whenever the library row changes, as it does when an import brings the file back.
    var noFile by remember(book) { mutableStateOf(false) }
    LaunchedEffect(book) {
        if (book != null) noFile = withContext(Dispatchers.IO) { !File(book.localPath).isFile }
    }
    val needsFile = item.status == QueueStatus.READY && (book == null || noFile)
    // Opening such a book offers to download it again.
    val restorable = needsFile && book?.downloadUrl?.startsWith("http") == true
    val needsHelp = needsFile || item.status == QueueStatus.UNAVAILABLE || item.status == QueueStatus.FAILED
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val choosing = item.status == QueueStatus.CHOOSE
        val awaiting = item.status == QueueStatus.AWAITING_IMPORT
        val isProtected = item.status == QueueStatus.FAILED && item.protectedEpub
        var menu by remember(item.id) { mutableStateOf(false) }
        var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
        var storesOpen by rememberSaveable(item.id) { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth()) {
            Box(Modifier.weight(1f)) { QueueBook(item, book, state, needsFile) }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Filled.MoreVert, stringResource(R.string.library_more_book, queueTitle(item, book)))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable
                    fun Action(label: Int, enabled: Boolean = true, action: () -> Unit) {
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            enabled = enabled, onClick = { menu = false; action() },
                        )
                    }
                    if (awaiting) Action(R.string.queue_resume_catalog) { store.retry(item.id) }
                    if (choosing || isProtected) {
                        Action(if (choosing) R.string.queue_ui_check_again else R.string.common_retry, !state.paused) {
                            store.retry(item.id)
                        }
                    }
                    if (needsHelp || choosing) {
                        val query = book?.title ?: item.title
                        if (query.isNotBlank()) Action(R.string.queue_ui_search) { onSearchCatalog(query) }
                        if (!needsFile || restorable) Action(R.string.common_import_epub, action = onImport)
                    }
                    if (!isProtected && item.status != QueueStatus.READY && item.title.isNotBlank()) {
                        Action(R.string.book_stores_action) { storesOpen = true }
                    }
                    if (item.source == QueueSource.INSIGHTS || !item.rationale.isNullOrBlank() || sourceBook != null) {
                        Action(if (expanded) R.string.common_show_less else R.string.queue_ui_rationale) {
                            expanded = !expanded
                        }
                    }
                    if (item.id != state.items.firstOrNull()?.id) Action(R.string.plan_first, action = onFirst)
                    Action(R.string.plan_remove, action = onRemove)
                }
            }
        }
        if (storesOpen) BookStoreDialog(item, onImport, onDismiss = { storesOpen = false }) { isbns ->
            store.awaitImport(item.id, isbns)
            storesOpen = false
        }
        if (!needsFile && result != null) {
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
        if (awaiting) {
            Text(stringResource(R.string.queue_import_hint), style = MaterialTheme.typography.bodySmall)
        }
        when {
            book != null && item.status == QueueStatus.READY && (!needsFile || restorable) ->
                FilledTonalButton(onClick = { onOpen(book.id) }) {
                    Text(stringResource(if (restorable) R.string.storage_restore_title else R.string.common_open_in_reader))
                }
            awaiting || needsFile ->
                FilledTonalButton(onClick = onImport) { Text(stringResource(R.string.common_import_epub)) }
            isProtected ->
                TextButton(onClick = { storesOpen = true }) { Text(stringResource(R.string.book_stores_action)) }
            needsHelp || item.status == QueueStatus.WAITING ->
                TextButton(enabled = !state.paused, onClick = { store.retry(item.id) }) { Text(stringResource(R.string.common_retry)) }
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
