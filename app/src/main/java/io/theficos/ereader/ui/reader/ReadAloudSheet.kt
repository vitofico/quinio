package io.theficos.ereader.ui.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.theficos.quire.R
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadAloudSheet(
    chapterKey: String, load: suspend () -> Pair<String, String?>?, onDismiss: () -> Unit,
    moveSection: suspend (Int) -> Boolean = { false },
    openSentence: suspend (String) -> Boolean = { false },
    accountScope: String = "device-local",
) {
    // Account changes discard the complete speech session, including suspended section moves.
    key(accountScope) {
        ReadAloudAccountSheet(chapterKey, load, onDismiss, moveSection, openSentence, accountScope)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadAloudAccountSheet(
    chapterKey: String, load: suspend () -> Pair<String, String?>?, onDismiss: () -> Unit,
    moveSection: suspend (Int) -> Boolean,
    openSentence: suspend (String) -> Boolean,
    accountScope: String,
) {
    val context = LocalContext.current
    val controller = remember(accountScope) { ReadAloudController(context) }
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    var moving by remember { mutableStateOf(false) }
    var moveFailed by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) controller.interrupt()
        }
        val noisy = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) controller.interrupt()
            }
        }
        ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); context.unregisterReceiver(noisy); controller.close() }
    }
    DisposableEffect(chapterKey, controller) { controller.unload(); onDispose { controller.pause() } }
    LaunchedEffect(chapterKey, accountScope) {
        // Stop the previous chapter before waiting for a WebView round trip.
        controller.unload()
        if (!moving) { val source = load(); controller.load(source?.first.orEmpty(), source?.second) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.reader_read_aloud), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.reader_read_aloud_detail))
            if (!state.ready && !state.unavailable) Text(stringResource(R.string.common_loading))
            if (state.unavailable) Text(stringResource(R.string.reader_voice_unavailable), color = MaterialTheme.colorScheme.error)
            SpokenSentence(state.sentence, state.speaking)
            if (state.interrupted) Text(stringResource(R.string.reader_speech_interrupted))
            var voicesExpanded by remember(accountScope, chapterKey) { mutableStateOf(false) }
            val uiLocale = LocalConfiguration.current.locales[0]
            Text(stringResource(R.string.reader_speech_offline_voice), style = MaterialTheme.typography.labelLarge)
            Box {
                TextButton(onClick = { voicesExpanded = true }, enabled = state.voices.isNotEmpty() && !moving) {
                    val chosen = state.voices.indexOfFirst { it.id == state.selectedVoice }
                    Text(if (chosen < 0) stringResource(R.string.reader_speech_offline_voice) else
                        stringResource(R.string.reader_speech_voice_choice,
                            Locale.forLanguageTag(state.voices[chosen].language).getDisplayName(uiLocale), chosen + 1))
                }
                DropdownMenu(expanded = voicesExpanded, onDismissRequest = { voicesExpanded = false }) {
                    state.voices.forEachIndexed { index, voice ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.reader_speech_voice_choice, Locale.forLanguageTag(voice.language).getDisplayName(uiLocale), index + 1)) },
                            onClick = { controller.voice(voice.id); voicesExpanded = false },
                            modifier = Modifier.semantics { selected = voice.id == state.selectedVoice },
                        )
                    }
                }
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

@Composable
internal fun SpokenSentence(sentence: String, speaking: Boolean) {
    val description = stringResource(if (speaking) R.string.reader_speech_speaking else R.string.reader_speech_sentence_paused)
    Text(stringResource(R.string.reader_speech_current_sentence), style = MaterialTheme.typography.labelLarge)
    Surface(
        color = if (speaking) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (speaking) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().testTag("reader_spoken_sentence").semantics(mergeDescendants = true) {
            selected = speaking; stateDescription = description
        },
    ) {
        Text(sentence, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(12.dp))
    }
}
