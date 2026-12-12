package io.theficos.ereader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.readium.r2.shared.publication.Locator
import io.theficos.quire.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderNavigationSheet(
    chapters: List<ReaderChapter>, current: Locator?, search: BookSearchState,
    onSearch: (String, Int) -> Unit, onCancelSearch: () -> Unit,
    onJump: (Locator) -> Unit, onDismiss: () -> Unit,
    edition: String, currentReference: suspend () -> String?, openReference: (ReaderReference) -> Boolean,
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf(search.query) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // The modal owns a separate Android window and focus manager.
        val focus = LocalFocusManager.current
        fun submit(offset: Int = 0) {
            if (query.isBlank() || search.busy) return
            focus.clearFocus()
            onSearch(query, offset)
        }
        key(tab, search.offset) {
            LazyColumn(
                Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(stringResource(R.string.reader_navigate), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = tab == 0, onClick = { onCancelSearch(); tab = 0 }, label = { Text(stringResource(R.string.reader_contents)) })
                        FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text(stringResource(R.string.reader_search_book)) })
                    }
                    if (edition.length == 12) FilterChip(selected = tab == 2, onClick = {
                        onCancelSearch()
                        tab = 2
                    }, label = { Text(stringResource(R.string.reader_reference)) })
                }
                if (tab == 2) {
                    item { Column { ReferenceControls(edition, current, currentReference, openReference) } }
                } else if (tab == 0) {
                    val currentChapter = currentChapterIndex(chapters, current)
                    itemsIndexed(chapters) { index, chapter ->
                        val active = index == currentChapter
                        Text(chapter.title.ifBlank { stringResource(R.string.reader_section_number, index + 1) },
                            Modifier.fillMaxWidth().clickable { onJump(chapter.locator) }
                                .semantics { selected = active }.padding(start = (chapter.depth * 16).dp, top = 14.dp, bottom = 14.dp),
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                } else {
                    item {
                        OutlinedTextField(
                            value = query, onValueChange = { onCancelSearch(); query = it.limitBookQuery() },
                            label = { Text(stringResource(R.string.reader_search_book)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { submit() }),
                        )
                        Row {
                            TextButton(onClick = { submit() }, enabled = query.isNotBlank() && !search.busy) { Text(stringResource(R.string.common_search)) }
                            if (search.busy) TextButton(onClick = onCancelSearch) { Text(stringResource(R.string.common_cancel)) }
                        }
                    }
                    if (query.trim() == search.query && search.query.isNotEmpty()) {
                        item {
                            when {
                                search.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                search.cancelled -> Text(stringResource(R.string.reader_search_cancelled))
                                search.failed -> Text(stringResource(R.string.reader_search_failed), color = MaterialTheme.colorScheme.error)
                                search.results.isEmpty() -> Text(stringResource(R.string.reader_search_empty))
                                search.offset > 0 -> TextButton(onClick = { submit(search.offset - ReaderBookSearch.MAX_RESULTS) }) {
                                    Text(stringResource(R.string.reader_matches_previous))
                                }
                            }
                        }
                        itemsIndexed(search.results) { _, locator ->
                            Column(Modifier.fillMaxWidth().clickable { onJump(locator) }.padding(vertical = 12.dp)) {
                                locator.title?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                                Text(listOfNotNull(locator.text.before, locator.text.highlight, locator.text.after).joinToString(""))
                            }
                        }
                        if (search.truncated) item {
                            TextButton(onClick = { submit(search.offset + ReaderBookSearch.MAX_RESULTS) }) {
                                Text(stringResource(R.string.reader_matches_next))
                            }
                        }
                    }
                }
            }
        }
    }
}
