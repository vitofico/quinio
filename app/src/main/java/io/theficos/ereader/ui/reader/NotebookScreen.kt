package io.theficos.ereader.ui.reader

import androidx.compose.foundation.layout.Arrangement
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
    val terms = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (terms.isEmpty()) return items
    return items.filter { item ->
        val text = listOfNotNull(item.text, item.comment, item.bookTitle, item.bookAuthor).joinToString("\n")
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
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
        Text(stringResource(R.string.reader_notebook), style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(stringResource(R.string.reader_notebook_search)) }, modifier = Modifier.fillMaxWidth())
        val found = searchNotebook(items, query)
        if (found.isEmpty()) Text(stringResource(R.string.reader_notebook_empty))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(found, key = { it.id }) { item ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
}
