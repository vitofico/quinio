package io.theficos.ereader.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.theficos.ereader.reader.ProgressTracker
import io.theficos.ereader.reader.ReaderPlace
import io.theficos.ereader.ui.components.StatusText
import io.theficos.quire.R
import org.readium.r2.shared.publication.Locator

internal data class PlaceRow(val place: ReaderPlace, val at: Locator?) {
    val progression: Double? get() = at?.locations?.totalProgression
}

/** Places without a readable position keep their saved order, at the end. */
internal fun placesInBookOrder(places: List<ReaderPlace>): List<PlaceRow> =
    places.map { PlaceRow(it, ProgressTracker.parseOrNull(it.locator)) }.sortedBy { it.progression ?: Double.MAX_VALUE }

/** Chapter and percent: where a bookmark is, and its name when the reader types none. */
@Composable
private fun placeLabel(at: Locator?): String {
    val percent = at?.locations?.totalProgression?.let { stringResource(R.string.common_reading_percent, (it * 100).toInt()) }
    return listOfNotNull(at?.title?.takeIf(String::isNotBlank), percent).joinToString(" · ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderBookmarksSheet(
    places: List<ReaderPlace>, busy: Boolean, failed: Boolean, scope: String, current: Locator?,
    onSave: (String, ReaderPlace?) -> Unit, onRemove: (String) -> Unit, onRestore: (ReaderPlace) -> Unit,
    onJump: (ReaderPlace) -> Boolean, onDismiss: () -> Unit,
) {
    var jumpFailed by remember(scope) { mutableStateOf(false) }
    var name by rememberSaveable(scope) { mutableStateOf("") }
    var editing by rememberSaveable(scope) { mutableStateOf<String?>(null) }
    val selected = places.firstOrNull { it.id == editing }
    LaunchedEffect(editing, selected, busy, failed) {
        if (!busy && !failed && editing != null && selected == null) {
            editing = null
            name = ""
        }
    }
    // The bookmarks as they were when Save was tapped: a changed list is what says it worked.
    var savingFrom by remember(scope) { mutableStateOf<List<ReaderPlace>?>(null) }
    LaunchedEffect(places, failed) {
        if (failed) savingFrom = null
        else if (savingFrom != null && savingFrom != places) {
            savingFrom = null
            editing = null
            name = ""
        }
    }
    val snackbar = remember { SnackbarHostState() }
    var removing by remember(scope) { mutableStateOf<ReaderPlace?>(null) }
    val removed = removing?.takeIf { place -> places.none { it.id == place.id } }
    val removedMessage = stringResource(R.string.reader_place_removed)
    val undo = stringResource(R.string.common_undo)
    LaunchedEffect(removed) {
        val place = removed ?: return@LaunchedEffect
        if (snackbar.showSnackbar(removedMessage, undo, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) onRestore(place)
        removing = null
    }
    val rows = remember(places) { placesInBookOrder(places) }
    val here = placeLabel(current)
    val given = if (editing == null) name.ifBlank { here } else name
    // Naming the page again is a choice; tapping twice without a name is not.
    val alreadyHere = name.isBlank() && rows.any { it.at?.href == current?.href && it.progression == current?.locations?.totalProgression }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.reader_places), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(value = name, onValueChange = { name = it.take(200) }, label = { Text(stringResource(R.string.reader_place_name)) },
                placeholder = if (editing == null) ({ Text(here) }) else null, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = {
                if (selected != null && given.trim() == selected.name) { editing = null; name = "" }
                else { savingFrom = places; onSave(given, selected) }
            }, enabled = !busy && given.isNotBlank() && if (editing == null) !alreadyHere else selected != null) {
                Text(stringResource(if (editing == null) R.string.reader_place_add else R.string.common_save))
            }
            if (editing != null) TextButton(onClick = { editing = null; name = "" }) { Text(stringResource(R.string.common_cancel)) }
            if (failed) StatusText(stringResource(R.string.reader_place_failed))
            if (jumpFailed) StatusText(stringResource(R.string.reader_jump_failed))
            if (places.isEmpty()) Text(stringResource(R.string.reader_places_empty))
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(rows, key = { it.place.id }) { row ->
                    val place = row.place
                    Column(Modifier.padding(vertical = 8.dp)) {
                        Text(place.name, style = MaterialTheme.typography.titleMedium)
                        placeLabel(row.at).takeIf { it.isNotEmpty() && it != place.name }?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row {
                            TextButton(onClick = { jumpFailed = !onJump(place) }, enabled = !busy) { Text(stringResource(R.string.reader_read_here)) }
                            TextButton(onClick = { editing = place.id; name = place.name }, enabled = !busy) { Text(stringResource(R.string.reader_memory_edit)) }
                            TextButton(onClick = { removing = place; onRemove(place.id) }, enabled = !busy) { Text(stringResource(R.string.common_delete)) }
                        }
                    }
                }
            }
            SnackbarHost(snackbar)
        }
    }
}
