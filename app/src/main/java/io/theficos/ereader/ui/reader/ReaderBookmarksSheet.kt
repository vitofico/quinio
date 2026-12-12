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
import androidx.compose.ui.unit.dp
import io.theficos.ereader.reader.ReaderPlace
import io.theficos.quire.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderBookmarksSheet(
    places: List<ReaderPlace>, busy: Boolean, failed: Boolean, scope: String,
    onSave: (String, ReaderPlace?) -> Unit, onRemove: (String) -> Unit,
    onJump: (ReaderPlace) -> Unit, onDismiss: () -> Unit,
) {
    var name by rememberSaveable(scope) { mutableStateOf("") }
    var editing by rememberSaveable(scope) { mutableStateOf<String?>(null) }
    val selected = places.firstOrNull { it.id == editing }
    androidx.compose.runtime.LaunchedEffect(editing, selected, busy, failed) {
        if (!busy && !failed && editing != null && selected == null) {
            editing = null
            name = ""
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.reader_places), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(value = name, onValueChange = { name = it.take(200) }, label = { Text(stringResource(R.string.reader_place_name)) }, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = { if (editing == null || selected != null) onSave(name, selected) }, enabled = !busy && name.isNotBlank() && (editing == null || selected != null)) {
                Text(stringResource(if (editing == null) R.string.reader_place_add else R.string.common_save))
            }
            if (editing != null) TextButton(onClick = { editing = null; name = "" }) { Text(stringResource(R.string.common_cancel)) }
            if (failed) Text(stringResource(R.string.reader_place_failed), color = MaterialTheme.colorScheme.error)
            if (places.isEmpty()) Text(stringResource(R.string.reader_places_empty))
            LazyColumn {
                items(places, key = { it.id }) { place ->
                    Column(Modifier.padding(vertical = 8.dp)) {
                        Text(place.name, style = MaterialTheme.typography.titleMedium)
                        Row {
                            TextButton(onClick = { onJump(place) }, enabled = !busy) { Text(stringResource(R.string.reader_read_here)) }
                            TextButton(onClick = { editing = place.id; name = place.name }, enabled = !busy) { Text(stringResource(R.string.reader_memory_edit)) }
                            TextButton(onClick = { onRemove(place.id) }, enabled = !busy) { Text(stringResource(R.string.common_delete)) }
                        }
                    }
                }
            }
        }
    }
}
