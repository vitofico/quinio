package io.theficos.ereader.ui.reader

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.theficos.quire.R
import kotlinx.coroutines.launch

/**
 * A full-height sheet for typed text. While [unsaved], a swipe down, a tap outside or Back asks
 * before the text is thrown away; while [locked], they do nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DraftSheet(
    unsaved: Boolean,
    onDismiss: () -> Unit,
    locked: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val currentUnsaved by rememberUpdatedState(unsaved)
    val currentLocked by rememberUpdatedState(locked)
    var asking by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // A refused swipe or tap outside never reaches onDismissRequest, so the question starts here.
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { next ->
            when {
                next != SheetValue.Hidden -> true
                currentLocked -> false
                currentUnsaved -> { asking = true; false }
                else -> true
            }
        },
    )
    ModalBottomSheet(
        // Back has already slid the sheet away by now, so staying means bringing it back.
        onDismissRequest = {
            when {
                locked -> scope.launch { sheetState.show() }
                unsaved -> asking = true
                else -> onDismiss()
            }
        },
        sheetState = sheetState,
        content = content,
    )
    if (asking) DiscardDialog(
        title = stringResource(R.string.reader_discard_title),
        keep = stringResource(R.string.reader_keep_editing),
        onDiscard = { asking = false; onDismiss() },
        onKeep = { asking = false; scope.launch { sheetState.show() } },
    )
}

@Composable
internal fun DiscardDialog(title: String, keep: String, onDiscard: () -> Unit, onKeep: () -> Unit, text: String? = null) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        confirmButton = { TextButton(onClick = onDiscard) { Text(stringResource(R.string.common_discard)) } },
        dismissButton = { TextButton(onClick = onKeep) { Text(keep) } },
    )
}
