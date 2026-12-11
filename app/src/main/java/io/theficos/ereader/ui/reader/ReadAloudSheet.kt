package io.theficos.ereader.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.theficos.quire.R
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadAloudSheet(
    chapterKey: String, load: suspend () -> Pair<String, String?>?, onDismiss: () -> Unit,
    moveSection: suspend (Int) -> Boolean = { false },
    openSentence: suspend (String) -> Boolean = { false },
) {
    val context = LocalContext.current
    val controller = remember { ReadAloudController(context) }
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    var moving by remember { mutableStateOf(false) }
    var moveFailed by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) controller.pause() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); controller.close() }
    }
    LaunchedEffect(chapterKey) { if (!moving) { val source = load(); controller.load(source?.first.orEmpty(), source?.second) } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.reader_read_aloud), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.reader_read_aloud_detail))
            if (state.unavailable) Text(stringResource(R.string.reader_voice_unavailable), color = MaterialTheme.colorScheme.error)
            Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                Text(state.sentence, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(12.dp))
            }
            if (moveFailed) Text(stringResource(R.string.reader_speech_navigation_failed), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { scope.launch {
                controller.pause(); moving = true; moveFailed = false
                try { if (openSentence(state.sentence)) onDismiss() else moveFailed = true }
                finally { moving = false }
            } }, enabled = state.sentence.isNotBlank() && !moving) { Text(stringResource(R.string.reader_speech_open_sentence)) }
            Row {
                listOf(-1 to R.string.reader_speech_previous_section, 1 to R.string.reader_speech_next_section).forEach { (offset, label) ->
                    TextButton(onClick = { scope.launch {
                        controller.pause(); moving = true; moveFailed = false
                        try {
                            if (moveSection(offset)) { val source = load(); controller.load(source?.first.orEmpty(), source?.second) }
                            else { moveFailed = true; val source = load(); controller.load(source?.first.orEmpty(), source?.second) }
                        } finally { moving = false }
                    } }, enabled = !moving) { Text(stringResource(label)) }
                }
            }
            Row {
                TextButton(onClick = controller::play, enabled = state.ready && !state.playing && !moving) { Text(stringResource(R.string.reader_speech_play)) }
                TextButton(onClick = controller::pause, enabled = state.playing) { Text(stringResource(R.string.reader_speech_pause)) }
            }
            val speedLabel = stringResource(R.string.reader_speech_speed, state.speed)
            Text(speedLabel)
            Slider(value = state.speed, onValueChange = controller::speed, valueRange = 0.75f..2f, steps = 4,
                modifier = Modifier.semantics { contentDescription = speedLabel })
        }
    }
}
