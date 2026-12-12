package io.theficos.ereader.ui.reader

import android.content.Context
import io.theficos.ereader.ui.components.LabeledCheckbox
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.theficos.ereader.core.model.Highlight
import io.theficos.quire.R

internal fun searchNotebook(items: List<Highlight>, query: String): List<Highlight> {
    val terms = Regex(""""([^"]+)"|(\S+)""").findAll(query).map { it.groups[1]?.value ?: it.value }.toList()
    return items.filter { item ->
        if (item.deletedAt != null) return@filter false
        val text = listOf(item.text, item.comment.orEmpty(), item.bookTitle, item.bookAuthor.orEmpty()).joinToString(" ")
        terms.all { text.contains(it, ignoreCase = true) }
    }
}

/** Owning route supplies only the current account's notebook and resolves downloaded editions. */
@Composable
fun NotebookScreen(
    items: List<Highlight>, ownerScope: String,
    canOpen: (Highlight) -> Boolean, onOpen: (Highlight) -> Unit, onBack: () -> Unit,
) {
    var query by rememberSaveable(ownerScope) { mutableStateOf("") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val found = remember(items, query) { searchNotebook(items, query) }
    val prefs = remember(context) { context.getSharedPreferences("notebook_review", Context.MODE_PRIVATE) }
    var deck by remember(ownerScope) { mutableStateOf<List<String>?>(null) }
    val activeCards = deck?.mapNotNull { id -> items.find { it.id == id && it.deletedAt == null } }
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
    var exporting by remember(ownerScope) { mutableStateOf(false) }
    var notes by remember(ownerScope) { mutableStateOf(false) }
    var locations by remember(ownerScope) { mutableStateOf(false) }
    var selected by remember(ownerScope, query) { mutableStateOf(emptySet<String>()) }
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
            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(stringResource(R.string.reader_notebook_search)) }, modifier = Modifier.fillMaxWidth())
            if (found.isNotEmpty()) {
                TextButton(onClick = { deck = duePassages(found, System.currentTimeMillis()) { prefs.getLong("$ownerScope:$it", 0) } }) {
                    Text(stringResource(R.string.notebook_review))
                }
                TextButton(onClick = { exporting = !exporting }) { Text(stringResource(R.string.notebook_export)) }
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
        items(found, key = { it.id }) { item ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (exporting) LabeledCheckbox(stringResource(R.string.discuss_select), item.id in selected) {
                        selected = if (it) selected + item.id else selected - item.id
                    }
                    Text(item.bookTitle, style = MaterialTheme.typography.titleMedium)
                    item.bookAuthor?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                    Text(item.text)
                    item.comment?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (canOpen(item)) TextButton(onClick = { onOpen(item) }) { Text(stringResource(R.string.reader_read_here)) }
                    else Text(stringResource(R.string.reader_not_downloaded), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
