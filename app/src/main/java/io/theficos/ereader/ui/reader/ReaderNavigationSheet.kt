package io.theficos.ereader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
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
    map: ReaderMap? = null,
    reachedFragment: suspend (List<String>) -> String? = { null },
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf(search.query) }
    val scope = rememberCoroutineScope()
    val previous = remember(current) { ReaderBookSearch(scope) }
    DisposableEffect(previous) { onDispose { previous.cancel() } }
    val mentions by previous.state.collectAsState()
    val visible = if (tab == 4) mentions else search
    var selectedSection by remember { mutableStateOf<Int?>(null) }
    val sections = remember(map?.order, chapters, tab) {
        if (tab == 3 && map != null) mapSections(chapters, map.order) else emptyList()
    }
    var marks by remember(tab, map?.places, map?.highlights) { mutableStateOf<Map<String, List<MapMark>>>(emptyMap()) }
    LaunchedEffect(tab, map?.places, map?.highlights) {
        if (tab == 3 && map != null) marks = withContext(Dispatchers.Default) { mapMarks(map) }
    }
    var reached by remember(chapters, current) { mutableStateOf<String?>(null) }
    LaunchedEffect(chapters, current) {
        val shared = sharedFragments(chapters, current)
        if (shared.isNotEmpty()) reached = reachedFragment(shared)
    }
    fun switch(to: Int) {
        onCancelSearch()
        previous.cancel()
        tab = to
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // The modal owns a separate Android window and focus manager.
        val focus = LocalFocusManager.current
        fun submit(offset: Int = 0) {
            if (query.isBlank() || visible.busy) return
            focus.clearFocus()
            if (tab == 4 && map != null) previous.start(query, offset) { text, start ->
                withContext(Dispatchers.Main.immediate) { map.past(text, start) }
            } else onSearch(query, offset)
        }
        key(tab, visible.offset) {
            LazyColumn(
                Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Text(stringResource(R.string.reader_navigate), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = tab == 0, onClick = { switch(0) }, label = { Text(stringResource(R.string.reader_contents)) })
                        FilterChip(selected = tab == 1, onClick = { switch(1) }, label = { Text(stringResource(R.string.reader_search_book)) })
                    }
                    if (edition.length == 12) FilterChip(selected = tab == 2, onClick = {
                        switch(2)
                    }, label = { Text(stringResource(R.string.reader_reference)) })
                    if (map != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = tab == 3, onClick = { switch(3) }, label = { Text(stringResource(R.string.reader_map)) })
                        FilterChip(selected = tab == 4, onClick = { switch(4) }, label = { Text(stringResource(R.string.reader_past)) })
                    }
                }
                if (tab == 3 && map != null) {
                    bookMapRows(map, sections, marks, selectedSection, { selectedSection = if (selectedSection == it) null else it }, onJump)
                } else if (tab == 2) {
                    item { Column { ReferenceControls(edition, current, currentReference, openReference) } }
                } else if (tab == 0) {
                    val currentChapter = currentChapterIndex(chapters, current, reached)
                    itemsIndexed(chapters) { index, chapter ->
                        val active = index == currentChapter
                        Text(chapter.title.ifBlank { stringResource(R.string.reader_section_number, index + 1) },
                            Modifier.fillMaxWidth().clickable { onJump(chapter.locator) }
                                .semantics { selected = active }.padding(start = (chapter.depth * 16).dp, top = 14.dp, bottom = 14.dp),
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                } else {
                    item {
                        if (tab == 4) Text(stringResource(R.string.reader_past_hint))
                        OutlinedTextField(
                            value = query, onValueChange = { onCancelSearch(); previous.cancel(); query = it.limitBookQuery() },
                            label = { Text(stringResource(R.string.reader_search_book)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { submit() }),
                        )
                        Row {
                            TextButton(onClick = { submit() }, enabled = query.isNotBlank() && !visible.busy) { Text(stringResource(R.string.common_search)) }
                            if (visible.busy) TextButton(onClick = { onCancelSearch(); previous.cancel() }) { Text(stringResource(R.string.common_cancel)) }
                        }
                    }
                    if (query.trim() == visible.query && visible.query.isNotEmpty()) {
                        item {
                            when {
                                visible.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                visible.cancelled -> Text(stringResource(R.string.reader_search_cancelled))
                                visible.failed -> Text(stringResource(R.string.reader_search_failed), color = MaterialTheme.colorScheme.error)
                                visible.results.isEmpty() -> Text(stringResource(R.string.reader_search_empty))
                                visible.offset > 0 -> TextButton(onClick = { submit(visible.offset - ReaderBookSearch.MAX_RESULTS) }) {
                                    Text(stringResource(R.string.reader_matches_previous))
                                }
                            }
                        }
                        itemsIndexed(visible.results) { _, locator ->
                            Column(Modifier.fillMaxWidth().clickable { onJump(locator) }.padding(vertical = 12.dp)) {
                                locator.title?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                                Text(listOfNotNull(locator.text.before, locator.text.highlight, locator.text.after).joinToString(""))
                            }
                        }
                        if (visible.truncated) item {
                            TextButton(onClick = { submit(visible.offset + ReaderBookSearch.MAX_RESULTS) }) {
                                Text(stringResource(R.string.reader_matches_next))
                            }
                        }
                    }
                }
            }
        }
    }
}
