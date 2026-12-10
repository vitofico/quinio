package io.theficos.ereader.ui.bookdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.data.ai.COVER_DRAW
import io.theficos.ereader.data.ai.COVER_FIND
import io.theficos.ereader.data.ai.COVER_KEEP
import io.theficos.ereader.data.ai.COVER_PAINT
import io.theficos.ereader.ui.components.CoverImage
import io.theficos.ereader.ui.components.RadioOptionRow
import io.theficos.quire.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickCoverSheet(
    sheet: CoverSheetState,
    shown: Document,
    onChoose: (String) -> Unit,
    onLoad: () -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
) {
    val saving by rememberUpdatedState(sheet.saving)
    ModalBottomSheet(
        onDismissRequest = { if (!saving) onClose() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || !saving },
        ),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.details_choose_cover),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.width(90.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val candidate = sheet.candidate?.path
                    val caption = stringResource(
                        if (candidate == null) R.string.details_current else R.string.details_cover_preview,
                    )
                    CoverImage(
                        source = candidate ?: shown.coverPath,
                        title = shown.title,
                        author = shown.author,
                        modifier = Modifier.fillMaxWidth().height(135.dp),
                        contentDescription = caption,
                    )
                    Text(caption, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                }
                Column(Modifier.weight(1f).selectableGroup()) {
                    for (option in sheet.options) {
                        val label = when (option) {
                            COVER_FIND -> R.string.details_cover_find
                            COVER_DRAW -> R.string.details_cover_draw
                            COVER_PAINT -> R.string.details_cover_paint
                            else -> R.string.details_cover_keep
                        }
                        RadioOptionRow(
                            label = stringResource(label),
                            selected = sheet.choice == option,
                            onSelect = { onChoose(option) },
                        )
                    }
                }
            }

            val error = sheet.error
            if (sheet.loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(stringResource(if (sheet.choice == COVER_PAINT) R.string.details_cover_generating else R.string.details_cover_loading))
                }
            } else if (error != null) {
                Text(
                    error.asString(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            val hasPreview = sheet.candidate?.path != null
            val previewAction = when {
                sheet.loading || sheet.saving || sheet.choice == COVER_KEEP -> null
                sheet.choice == COVER_PAINT && sheet.waitingForArt -> R.string.details_cover_check
                error != null && (!hasPreview || sheet.artRequestId != null) -> R.string.common_retry
                sheet.choice == COVER_PAINT && sheet.canRegenerate && (hasPreview || sheet.currentIsIllustrated) ->
                    R.string.details_cover_regenerate
                sheet.choice == COVER_PAINT && !hasPreview -> R.string.details_cover_generate
                else -> null
            }
            if (hasPreview && previewAction != null) {
                TextButton(onClick = onLoad) { Text(stringResource(previewAction)) }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onClose, enabled = !sheet.saving) { Text(stringResource(R.string.reader_done)) }
                if (hasPreview) {
                    Button(onClick = onSave, enabled = sheet.canSave) {
                        Text(stringResource(R.string.details_cover_use))
                    }
                } else if (previewAction != null) {
                    Button(onClick = onLoad) {
                        Text(stringResource(previewAction))
                    }
                }
            }
        }
    }
}
