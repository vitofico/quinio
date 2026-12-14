package io.theficos.ereader.ui.reader

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.ui.components.LabeledCheckbox
import io.theficos.quire.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun searchNotebook(items: List<Highlight>, query: String): List<Highlight> {
    val terms = Regex(""""([^"]+)"|(\S+)""").findAll(query).map { it.groups[1]?.value ?: it.value }.toList()
    return items.filter { item ->
        if (item.deletedAt != null) return@filter false
        val text = listOf(item.text, item.comment.orEmpty(), item.bookTitle, item.bookAuthor.orEmpty()).joinToString(" ")
        terms.all { text.contains(it, ignoreCase = true) }
    }
}

// Match downloaded editions by content, even when the title or catalog aliases changed.
internal fun notebookBooks(found: List<Highlight>) = found.groupBy {
    it.identity.contentHash?.takeIf(String::isNotBlank)?.let { hash -> "hash:$hash" }
        ?: "identity:${it.identity}"
}

/** Owning route supplies only the current account's notebook and resolves downloaded editions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotebookScreen(
    items: List<Highlight>, ownerScope: String,
    canOpen: (Highlight) -> Boolean, onOpen: (Highlight) -> Unit, onBack: () -> Unit,
) {
    var query by rememberSaveable(ownerScope) { mutableStateOf("") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val found = remember(items, query) { searchNotebook(items, query) }
    val books = remember(found) { notebookBooks(found) }
    // Search has its own temporary folds. Clearing the query restores browsing exactly.
    // Keep unbounded book sets out of Android's saved-state bundle.
    var browsing by remember(ownerScope) { mutableStateOf<Set<String>?>(null) }
    var matches by remember(ownerScope, query) { mutableStateOf<Set<String>?>(null) }
    val expanded = if (query.isBlank()) {
        browsing ?: if (books.size == 1) books.keys else emptySet()
    } else matches ?: books.keys
    fun showBooks(keys: Set<String>) {
        if (query.isBlank()) browsing = keys else matches = keys
    }
    val prefs = remember(context) { context.getSharedPreferences("notebook_review", Context.MODE_PRIVATE) }
    var deck by remember(ownerScope) { mutableStateOf<List<String>?>(null) }
    val activeCards = deck?.mapNotNull { id -> items.find { it.id == id && it.deletedAt == null } }
    var exporting by remember(ownerScope) { mutableStateOf(false) }
    var selected by remember(ownerScope, query) { mutableStateOf(emptySet<String>()) }
    if (activeCards != null) {
        androidx.activity.compose.BackHandler { deck = null }
        LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { TextButton(onClick = { deck = null }) { Text(stringResource(R.string.common_back)) } }
            val card = activeCards.firstOrNull()
            if (card == null) item { Text(stringResource(R.string.notebook_done)) }
            else item(key = card.id) {
                var revealed by remember(card.id) { mutableStateOf(false) }
                Text(card.bookTitle, style = MaterialTheme.typography.titleLarge)
                Text(card.text)
                if (!revealed) {
                    TextButton(onClick = { revealed = true }) { Text(stringResource(R.string.notebook_reveal)) }
                } else {
                    card.comment?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                    fun grade(delay: Long) {
                        prefs.edit().putLong("$ownerScope:${card.id}", System.currentTimeMillis() + delay).apply()
                        deck = activeCards.drop(1).map { it.id }
                    }
                    TextButton(onClick = { grade(600_000L) }) { Text(stringResource(R.string.notebook_again)) }
                    TextButton(onClick = { grade(86_400_000L) }) { Text(stringResource(R.string.notebook_later)) }
                }
            }
        }
        return
    }
    var notes by remember(ownerScope) { mutableStateOf(false) }
    var locations by remember(ownerScope) { mutableStateOf(false) }
    var status by remember(ownerScope) { mutableStateOf<Int?>(null) }
    var pending by remember(ownerScope) { mutableStateOf<Set<String>?>(null) }
    val exportButtons = NotebookFormat.entries.map { format ->
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(format.mime)) { uri ->
            val ids = pending
            pending = null
            if (uri != null && ids != null) {
                val rows = found.filter { it.id in ids }
                scope.launch {
                    status = try {
                        withContext(Dispatchers.IO) {
                            check(rows.size == ids.size)
                            val text = exportNotebook(rows, format, notes, locations)
                            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(text) }
                        }
                        R.string.notebook_saved
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { R.string.notebook_failed }
                }
            }
        }
        format to picker
    }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
            Text(stringResource(R.string.reader_notebook), style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.reader_notebook_search)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                trailingIcon = if (query.isEmpty()) null else ({
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, stringResource(R.string.common_clear))
                    }
                }),
            )
            if (found.isNotEmpty()) {
                FlowRow {
                    TextButton(onClick = { deck = duePassages(found, System.currentTimeMillis()) { prefs.getLong("$ownerScope:$it", 0) } }) {
                        Text(stringResource(R.string.notebook_review))
                    }
                    TextButton(onClick = { exporting = !exporting }) { Text(stringResource(R.string.notebook_export)) }
                }
                if (exporting) {
                    val chosen = if (selected.isEmpty()) found else found.filter { it.id in selected }
                    Text(stringResource(R.string.notebook_scope, chosen.size))
                    LabeledCheckbox(stringResource(R.string.notebook_notes), notes) { notes = it }
                    LabeledCheckbox(stringResource(R.string.notebook_locations), locations) { locations = it }
                    exportButtons.forEach { (format, picker) ->
                        TextButton(enabled = pending == null && chosen.isNotEmpty(), onClick = {
                            status = null
                            pending = chosen.map { it.id }.toSet()
                            picker.launch("quinio-notebook.${format.extension}")
                        }) { Text(when (format) {
                            NotebookFormat.JSON -> "JSON"
                            NotebookFormat.MARKDOWN -> "Markdown"
                            NotebookFormat.ANNOTATION -> "Web Annotation (JSON-LD)"
                        }) }
                    }
                }
            } else Text(stringResource(R.string.reader_notebook_empty))
            status?.let { Text(stringResource(it)) }
        }
        if (books.size > 1) item {
            FlowRow {
                TextButton(enabled = !expanded.containsAll(books.keys), onClick = { showBooks(books.keys.toSet()) }) {
                    Text(stringResource(R.string.notebook_expand_all))
                }
                TextButton(enabled = books.keys.any { it in expanded }, onClick = { showBooks(emptySet()) }) {
                    Text(stringResource(R.string.notebook_collapse_all))
                }
            }
        }
        books.forEach { (key, rows) ->
            val open = key in expanded
            item(key = "book:$key") {
                val count = if (exporting) rows.count { it.id in selected } else 0
                NotebookBookHeader(rows.first(), rows.size, count, open) {
                    showBooks(if (open) expanded - key else expanded + key)
                }
            }
            if (!open) return@forEach
            if (exporting) item(key = "select:$key") {
                LabeledCheckbox(stringResource(R.string.notebook_select_book), rows.all { it.id in selected }) { checked ->
                    val ids = rows.map { it.id }.toSet()
                    selected = if (checked) selected + ids else selected - ids
                }
            }
            items(rows, key = { "passage:${it.id}" }) { item ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (exporting) LabeledCheckbox(stringResource(R.string.discuss_select), item.id in selected) {
                            selected = if (it) selected + item.id else selected - item.id
                        }
                        Text(item.text)
                        item.comment?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (canOpen(item)) TextButton(onClick = { onOpen(item) }) { Text(stringResource(R.string.reader_read_here)) }
                        else Text(stringResource(R.string.reader_not_downloaded), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun NotebookBookHeader(first: Highlight, size: Int, selected: Int, open: Boolean, toggle: () -> Unit) {
    val state = stringResource(if (open) R.string.notebook_expanded else R.string.notebook_collapsed)
    OutlinedCard(onClick = toggle, modifier = Modifier.fillMaxWidth().semantics { stateDescription = state }) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(first.bookTitle.ifBlank { stringResource(R.string.notebook_untitled) }, style = MaterialTheme.typography.titleMedium)
                first.bookAuthor?.takeIf(String::isNotBlank)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val passages = pluralStringResource(R.plurals.notebook_passages, size, size)
                val selection = if (selected > 0) " · " + stringResource(R.string.notebook_selected, selected) else ""
                Text(passages + selection, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.rotate(if (open) 0f else -90f))
        }
    }
}
