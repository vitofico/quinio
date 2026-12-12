package io.theficos.ereader.ui.reader

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.theficos.ereader.ui.settings.SettingsSwitchRow
import io.theficos.quire.R
import kotlin.math.roundToInt

/** A session aid. Rotation preserves it, but it never changes the book or reading preferences. */
internal class ReadingGuideState(enabled: Boolean = false, position: Int = 50, thickness: Int = 2) {
    var enabled by mutableStateOf(enabled)
    var position by mutableIntStateOf(position)
    var thickness by mutableIntStateOf(thickness)

    fun move(delta: Int) {
        position = (position + delta).coerceIn(2, 98)
    }

    companion object {
        val Saver = listSaver<ReadingGuideState, Int>(
            save = { listOf(if (it.enabled) 1 else 0, it.position, it.thickness) },
            restore = { ReadingGuideState(it[0] == 1, it[1], it[2]) },
        )
    }
}

@Composable
internal fun rememberReadingGuide(documentId: Long) =
    rememberSaveable(documentId, saver = ReadingGuideState.Saver) { ReadingGuideState() }

// Draw inside the measured viewport. No extra layout, touch target or accessible element sits
// between Readium and the user, and moving the line cannot trigger a page resize.
internal fun Modifier.readingGuide(guide: ReadingGuideState, color: Color) =
    onPreviewKeyEvent { event ->
        when {
            !guide.enabled || event.type != KeyEventType.KeyDown -> return@onPreviewKeyEvent false
            event.key == Key.Escape -> guide.enabled = false
            event.isAltPressed && event.key == Key.DirectionUp -> guide.move(-3)
            event.isAltPressed && event.key == Key.DirectionDown -> guide.move(3)
            else -> return@onPreviewKeyEvent false
        }
        true
    }.drawWithContent {
        drawContent()
        if (guide.enabled) {
            val height = guide.thickness.dp.toPx().coerceAtMost(size.height)
            val top = (size.height * guide.position / 100f - height / 2f).coerceIn(0f, size.height - height)
            drawRect(color.copy(alpha = 0.6f), Offset(0f, top), Size(size.width, height))
        }
    }

@Composable
internal fun ReadingGuideControls(guide: ReadingGuideState) {
    SettingsSwitchRow(
        title = stringResource(R.string.reader_guide),
        description = stringResource(R.string.reader_guide_detail),
        checked = guide.enabled,
        onCheckedChange = { guide.enabled = it },
    )
    if (!guide.enabled) return
    val position = stringResource(R.string.reader_guide_position, guide.position)
    Text(position)
    Slider(
        value = guide.position.toFloat(), onValueChange = { guide.position = it.roundToInt() },
        valueRange = 2f..98f, steps = 95,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = position },
    )
    val thickness = stringResource(R.string.reader_guide_thickness, guide.thickness)
    Text(thickness)
    Slider(
        value = guide.thickness.toFloat(), onValueChange = { guide.thickness = it.roundToInt() },
        valueRange = 1f..8f, steps = 6,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = thickness },
    )
}
