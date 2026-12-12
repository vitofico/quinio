package io.theficos.ereader.ui.editions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.Highlight
import io.theficos.quire.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun Document.label() = "$title · ${identity.contentHash?.take(8)}"

@Composable
internal fun EditionReviewScreen(
    owner: String, books: List<Document>, marks: List<Highlight>, copies: EditionCopies, onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var sourceId by remember { mutableStateOf<Long?>(null) }
    var targetId by remember { mutableStateOf<Long?>(null) }
    val source = books.find { it.id == sourceId }
    val target = books.find { it.id == targetId }
    var rows by remember(source, target) { mutableStateOf<List<EditionMatch>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var history by remember(owner) { mutableStateOf(copies.history(owner)) }
    val active = remember(marks) { marks.filter { it.deletedAt == null }.associateBy { it.id } }
    val receipts = history.filter { it.copyId in active }
    val marked = remember(active) { active.values.mapNotNull { it.identity.contentHash }.toSet() }
    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                block()
                history = copies.history(owner)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
            Text(stringResource(R.string.edition_review), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.edition_explain))
            if (source != null) {
                TextButton(enabled = !busy, onClick = { sourceId = null; targetId = null }) {
                    Text(stringResource(R.string.edition_from) + " · " + source.label())
                }
            }
            if (target != null) {
                TextButton(enabled = !busy, onClick = { targetId = null }) {
                    Text(stringResource(R.string.edition_to) + " · " + target.label())
                }
            }
            if (source != null && target != null) {
                Button(enabled = !busy, onClick = {
                    runAction {
                        rows = null
                        rows = withContext(Dispatchers.IO) { compareEditions(source, target, marks) }
                    }
                }) { Text(stringResource(R.string.edition_compare)) }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) Text(stringResource(R.string.edition_failed), color = MaterialTheme.colorScheme.error)
        }
        if (source == null || target == null) {
            val choices = books.filter { book ->
                if (source == null) book.identity.contentHash in marked
                else book.id != source.id && book.identity.contentHash != source.identity.contentHash
            }
            item {
                Text(stringResource(if (source == null) R.string.edition_from else R.string.edition_to), style = MaterialTheme.typography.titleMedium)
                if (choices.isEmpty()) Text(stringResource(R.string.edition_empty))
            }
            items(choices) { book ->
                TextButton(enabled = !busy, onClick = {
                    if (source == null) { sourceId = book.id; targetId = null } else targetId = book.id
                }) { Text(book.label()) }
            }
        } else {
            items(rows.orEmpty(), key = { it.mark.id }) { row ->
                val mark = row.mark
                val receipt = receipts.find { it.key == copies.key(owner, mark, target) }
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Comparison(row)
                        mark.comment?.let { Text(it) }
                        if (receipt != null) {
                            TextButton(enabled = !busy, onClick = { runAction { copies.undo(owner, receipt) } }) {
                                Text(stringResource(R.string.edition_undo))
                            }
                        } else if (row.locator != null) {
                            Button(enabled = !busy && active[mark.id] == mark, onClick = {
                                runAction { copies.accept(owner, source, target, row) }
                            }) { Text(stringResource(R.string.edition_copy)) }
                        }
                    }
                }
            }
        }
        if (receipts.isNotEmpty()) item { Text(stringResource(R.string.edition_history), style = MaterialTheme.typography.titleLarge) }
        items(receipts) { receipt ->
            val copy = active.getValue(receipt.copyId)
            Column {
                Text(copy.bookTitle, style = MaterialTheme.typography.titleMedium)
                Text(copy.text)
                TextButton(enabled = !busy, onClick = { runAction { copies.undo(owner, receipt) } }) {
                    Text(stringResource(R.string.edition_undo))
                }
            }
        }
    }
}

@Composable
private fun Comparison(row: EditionMatch) {
    @Composable fun passages(modifier: Modifier) {
        listOf(row.original, row.destination).forEachIndexed { index, context ->
            Column(modifier) {
                Text(stringResource(if (index == 0) R.string.edition_from else R.string.edition_to),
                    style = MaterialTheme.typography.labelLarge)
                if (context == null && index == 1) {
                    Text(stringResource(if (row.multiple) R.string.edition_multiple else R.string.edition_no_match))
                } else {
                    context?.let { Text(it.href, style = MaterialTheme.typography.bodySmall) }
                    Text(buildAnnotatedString {
                        append(context?.before.orEmpty())
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(row.mark.text) }
                        append(context?.after.orEmpty())
                    })
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 500.dp) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { passages(Modifier.weight(1f)) }
        else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { passages(Modifier.fillMaxWidth()) }
    }
}
