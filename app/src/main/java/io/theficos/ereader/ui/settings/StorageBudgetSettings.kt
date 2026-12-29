package io.theficos.ereader.ui.settings

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.theficos.ereader.ui.components.QuireCard
import io.theficos.ereader.ui.components.StatusText
import io.theficos.quire.R

@Composable
internal fun StorageBudgetSettings(viewModel: SettingsViewModel) {
    val state by viewModel.storage.collectAsState()
    val context = LocalContext.current
    var exporting by rememberSaveable { mutableStateOf<Long?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/epub+zip")) { uri ->
        val id = exporting
        exporting = null
        if (uri != null && id != null) viewModel.exportStorageBook(id, uri, context.contentResolver)
    }
    QuireCard(Modifier.fillMaxWidth()) {
        Column {
            Text(stringResource(R.string.storage_budget_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.storage_budget_hint), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = viewModel::previewStorage, enabled = !state.busy) { Text(stringResource(R.string.storage_budget_review)) }
            if (state.preview == null) {
                if (state.failed) StatusText(stringResource(R.string.storage_budget_failed))
                if (state.exported) StatusText(stringResource(R.string.common_epub_saved), color = LocalContentColor.current)
            }
        }
    }
    if (state.preview != null) {
        StorageBudgetDialog(
            state = state,
            onReclaim = viewModel::reclaimStorage,
            onRestore = viewModel::restoreStorageBook,
            onExport = { book -> exporting = book.id; export.launch("${book.title.take(100)}.epub") },
            onDismiss = viewModel::dismissStorage,
        )
    }
}

@Composable
internal fun StorageBudgetDialog(
    state: StorageBudgetUiState,
    onReclaim: (Set<Long>) -> Unit,
    onRestore: (Long) -> Unit,
    onExport: (StorageBook) -> Unit,
    onDismiss: () -> Unit,
) {
    val preview = state.preview ?: return
    val context = LocalContext.current
    var target by remember { mutableStateOf("256") }
    var selected by remember(preview) { mutableStateOf(emptySet<Long>()) }
    val books = remember(preview) { preview.books.sortedBy { it.lastUsedAt } }
    val selectedBytes = remember(preview, selected) { preview.books.filter { it.id in selected }.sumOf { it.bytes } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.storage_budget_title)) },
        text = {
            Column(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.storage_budget_protection))
                            OutlinedTextField(value = target, onValueChange = { target = it.filter(Char::isDigit).take(6) },
                                label = { Text(stringResource(R.string.storage_budget_target)) }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                            TextButton(onClick = { selected = preview.suggest((target.toLongOrNull() ?: 0).coerceIn(0, 100000) * 1024 * 1024) }, enabled = !state.busy) {
                                Text(stringResource(R.string.storage_budget_suggest))
                            }
                            Text(stringResource(R.string.storage_budget_selected, Formatter.formatShortFileSize(context, selectedBytes)))
                        }
                    }
                    items(books, key = { it.id }) { book ->
                        StorageBookRow(
                            book = book,
                            selected = book.id in selected,
                            busy = state.busy,
                            onSelect = { if (it) selected += book.id else selected -= book.id },
                            onRestore = { onRestore(book.id) },
                            onExport = { onExport(book) },
                        )
                    }
                }
                // Below the list, so it is seen and read out wherever the list is scrolled.
                state.reclaimed?.let {
                    StatusText(stringResource(R.string.storage_budget_reclaimed, Formatter.formatShortFileSize(context, it.bytes), it.books),
                        color = LocalContentColor.current)
                }
                if (state.exported) StatusText(stringResource(R.string.common_epub_saved), color = LocalContentColor.current)
                if (state.failed) StatusText(stringResource(R.string.storage_budget_failed))
                if (state.busy) CircularProgressIndicator()
            }
        },
        confirmButton = { TextButton(enabled = !state.busy && selected.isNotEmpty(), onClick = { onReclaim(selected) }) { Text(stringResource(R.string.storage_budget_remove)) } },
        dismissButton = { TextButton(enabled = !state.busy, onClick = onDismiss) { Text(stringResource(R.string.batch_close)) } },
    )
}

@Composable
private fun StorageBookRow(
    book: StorageBook,
    selected: Boolean,
    busy: Boolean,
    onSelect: (Boolean) -> Unit,
    onRestore: () -> Unit,
    onExport: () -> Unit,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider()
        val source = book.source ?: stringResource(R.string.storage_no_recovery)
        val details = stringResource(R.string.storage_book_details, Formatter.formatShortFileSize(context, book.bytes),
            source, android.text.format.DateFormat.getDateFormat(context).format(java.util.Date(book.lastUsedAt)))
        SettingsSwitchRow(title = book.title, description = details, checked = selected,
            enabled = !busy && book.protection == null && book.bytes > 0,
            onCheckedChange = onSelect)
        book.protection?.let { Text(stringResource(it.label()), style = MaterialTheme.typography.bodySmall) }
        if (book.bytes > 0 && book.protection in listOf(StorageProtection.NO_SOURCE, StorageProtection.NOT_SHARED)) {
            TextButton(enabled = !busy, onClick = onExport) { Text(stringResource(R.string.storage_export)) }
        }
        if (book.bytes == 0L && book.source != null && book.protection != StorageProtection.OTHER_READER) {
            TextButton(enabled = !busy, onClick = onRestore) { Text(stringResource(R.string.storage_restore_title)) }
        }
    }
}

private fun StorageProtection.label(): Int = when (this) {
    StorageProtection.ACCOUNT -> R.string.storage_protected_account
    StorageProtection.OTHER_READER -> R.string.storage_protected_other_reader
    StorageProtection.PENDING -> R.string.storage_protected_pending
    StorageProtection.READING -> R.string.storage_protected_reading
    StorageProtection.ACTIVE -> R.string.storage_protected_active
    StorageProtection.NO_SOURCE -> R.string.storage_no_recovery
    StorageProtection.NOT_SHARED -> R.string.storage_protected_not_shared
    StorageProtection.OUTSIDE_LIBRARY -> R.string.storage_protected_path
}
