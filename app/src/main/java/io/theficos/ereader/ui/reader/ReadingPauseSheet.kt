package io.theficos.ereader.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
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
import io.theficos.ereader.data.local.db.MemoryBookmark
import io.theficos.quire.R

/** Deliberately opened from reader controls; never interrupts opening or rotating a book. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadingPauseSheet(
    memory: MemoryBookmark?,
    canReturn: Boolean,
    canSave: Boolean,
    error: Boolean,
    stoppingPoint: StoppingPoint?,
    onSave: (String, Boolean) -> Unit,
    onReturn: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    busy: Boolean = false,
    accountScope: String = "device-local",
    stoppingMinutes: IntRange? = null,
    sharing: PauseSharingState = PauseSharingState(),
    onShare: (Boolean) -> Unit = {},
    onRetrySharing: () -> Unit = {},
    onReplaceShared: () -> Unit = {},
    onUseShared: () -> Unit = {},
) {
    var showMinutes by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(accountScope, memory?.updatedAt, memory?.contentHash, memory?.accountKey) {
        mutableStateOf(memory?.note.orEmpty())
    }
    val noteTooLong = draft.codePointCount(0, draft.length) > 4000
    // This scrollable form needs the available viewport, particularly at large font sizes.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.reader_pause_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.reader_stop_title), style = MaterialTheme.typography.titleMedium)
            Text(if (stoppingPoint == null) stringResource(R.string.reader_stop_unavailable) else {
                val label = when (stoppingPoint.boundary) {
                    StopBoundary.SECTION -> R.string.reader_stop_section
                    StopBoundary.RESOURCE -> R.string.reader_stop_resource
                    StopBoundary.END -> R.string.reader_stop_end
                }
                stringResource(label, kotlin.math.ceil(stoppingPoint.fractionOfBook * 100).toInt())
            })
            Text(stringResource(R.string.reader_stop_basis), style = MaterialTheme.typography.bodySmall)
            if (stoppingMinutes != null) {
                io.theficos.ereader.ui.settings.SettingsSwitchRow(
                    title = stringResource(R.string.reader_stopping_time),
                    description = stringResource(R.string.reader_stopping_time_detail),
                    checked = showMinutes, onCheckedChange = { showMinutes = it },
                )
                if (showMinutes) Text(stringResource(R.string.reader_stopping_minutes, stoppingMinutes.first, stoppingMinutes.last))
            }
            Text(stringResource(R.string.reader_memory_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(if (sharing.enabled) R.string.reader_pause_shared_status else R.string.reader_memory_local), style = MaterialTheme.typography.bodySmall)
            if (sharing.available) {
                io.theficos.ereader.ui.settings.SettingsSwitchRow(
                    title = stringResource(R.string.reader_pause_share),
                    description = stringResource(R.string.reader_pause_share_detail),
                    checked = sharing.enabled, onCheckedChange = onShare,
                )
                if (sharing.busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                if (sharing.failed) {
                    Text(stringResource(R.string.reader_pause_share_failed), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onRetrySharing, enabled = !sharing.busy) { Text(stringResource(R.string.common_retry)) }
                }
                if (sharing.conflict) {
                    Text(stringResource(R.string.reader_pause_conflict), color = MaterialTheme.colorScheme.error)
                    Text(sharing.remote?.bookmark?.note ?: stringResource(R.string.reader_pause_shared_removed))
                    sharing.remote?.bookmark?.passage?.takeIf { it.isNotBlank() }?.let { Text(it) }
                    TextButton(onClick = onReplaceShared, enabled = !sharing.busy) { Text(stringResource(if (memory == null) R.string.reader_pause_delete_shared else R.string.reader_pause_replace_shared)) }
                    TextButton(onClick = onUseShared, enabled = !sharing.busy) { Text(stringResource(if (sharing.remote?.bookmark == null) R.string.reader_pause_delete_local else R.string.reader_pause_use_shared)) }
                }
            }
            if (memory != null) {
                Text(stringResource(R.string.reader_memory_saved), style = MaterialTheme.typography.labelLarge)
                if (memory.passage.isNotBlank()) Text(memory.passage)
                else Text(stringResource(R.string.reader_memory_no_passage))
                if (!canReturn) Text(stringResource(R.string.reader_memory_unavailable))
                TextButton(onClick = onReturn, enabled = canReturn && !busy) {
                    Text(stringResource(R.string.reader_memory_return))
                }
            }
            Text(stringResource(R.string.reader_memory_note), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = draft, onValueChange = { draft = it },
                label = { Text(stringResource(R.string.reader_memory_note_label)) },
                isError = noteTooLong,
                supportingText = if (noteTooLong) {{ Text(stringResource(R.string.reader_pause_note_limit)) }} else null,
                enabled = !busy, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
            if (error) Text(stringResource(R.string.reader_memory_error), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { onSave(draft, false) }, enabled = canSave && !busy && !noteTooLong && (memory == null || canReturn)) {
                Text(stringResource(if (memory == null) R.string.reader_memory_save else R.string.reader_memory_edit))
            }
            if (memory != null) {
                TextButton(onClick = { onSave(draft, true) }, enabled = canSave && !busy && !noteTooLong) {
                    Text(stringResource(R.string.reader_memory_replace))
                }
                TextButton(onClick = onRemove, enabled = !busy) { Text(stringResource(R.string.reader_memory_remove)) }
            }
        }
    }
}
