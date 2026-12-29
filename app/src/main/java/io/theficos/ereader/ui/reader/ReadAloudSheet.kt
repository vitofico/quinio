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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.ui.platform.LocalView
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
import io.theficos.ereader.ui.components.StatusText
import io.theficos.quire.R
import java.util.Locale
import kotlinx.coroutines.launch

/** The words of the chapter on screen and, to start there, those its page begins with. */
internal data class ChapterSpeech(
    val text: String, val language: String?, val startAt: String? = null, val progression: Double? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadAloudSheet(
    chapterKey: String, load: suspend () -> ChapterSpeech?, onDismiss: () -> Unit,
    moveSection: suspend (Int) -> Boolean = { false },
    openSentence: suspend (String) -> Boolean = { false },
    accountScope: String = "device-local",
    canMove: (Int) -> Boolean = { true },
) {
    // Account changes discard the complete speech session, including suspended section moves.
    key(accountScope) {
        ReadAloudAccountSheet(chapterKey, load, onDismiss, moveSection, openSentence, accountScope, canMove)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadAloudAccountSheet(
    chapterKey: String, load: suspend () -> ChapterSpeech?, onDismiss: () -> Unit,
    moveSection: suspend (Int) -> Boolean,
    openSentence: suspend (String) -> Boolean,
    accountScope: String,
    canMove: (Int) -> Boolean,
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
    // A dark screen pauses the app, which would stop the speech: hold it whatever the reading setting says.
    val view = LocalView.current
    DisposableEffect(view, state.playing) {
        view.keepScreenOn = state.playing
        onDispose { view.keepScreenOn = false }
    }
    var retry by remember(chapterKey) { mutableStateOf(0) }
    // A denied move leaves chapterKey unchanged. Keep the controller paused on its sentence.
    DisposableEffect(chapterKey, controller) { onDispose { controller.unload() } }
    LaunchedEffect(chapterKey, accountScope, retry, moving) {
        if (!moving && !controller.state.value.ready && controller.state.value.sentence.isEmpty()) {
            val source = load()
            controller.load(source?.text, source?.language, source?.startAt, source?.progression)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().padding(16.dp)) {
            Row {
                TextButton(onClick = controller::play, enabled = state.ready && !state.playing && !moving, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.reader_speech_play))
                }
                TextButton(onClick = controller::pause, enabled = state.playing) { Text(stringResource(R.string.reader_speech_pause)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.reader_read_aloud), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.reader_read_aloud_detail))
                if (!state.ready && !state.unavailable) StatusText(stringResource(R.string.common_loading), color = LocalContentColor.current)
                state.problem?.let { problem ->
                    StatusText(stringResource(when (problem) {
                        SpeechProblem.EMPTY -> R.string.reader_speech_empty
                        SpeechProblem.READ_FAILED -> R.string.reader_speech_read_failed
                        SpeechProblem.ENGINE -> R.string.reader_speech_engine_failed
                        SpeechProblem.NO_VOICE -> R.string.reader_speech_no_voice
                    }))
                    TextButton(onClick = {
                        if (problem == SpeechProblem.ENGINE || problem == SpeechProblem.NO_VOICE) controller.retryEngine()
                        else retry++
                    }, enabled = !moving) { Text(stringResource(R.string.common_retry)) }
                }
                if (state.sentence.isNotBlank()) SpokenSentence(state.sentence, state.speaking)
                if (state.interrupted) StatusText(stringResource(R.string.reader_speech_interrupted), color = LocalContentColor.current)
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
                if (moveFailed) StatusText(stringResource(R.string.reader_speech_navigation_failed))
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
                                moveFailed = !moveSection(offset)
                            } finally { moving = false }
                        } }, enabled = !moving && canMove(offset), modifier = Modifier.weight(1f)) { Text(stringResource(label)) }
                    }
                }
                var preview by remember { mutableStateOf<Float?>(null) }
                val speed = preview ?: state.speed
                val speedLabel = stringResource(R.string.reader_speech_speed, speed)
                Text(speedLabel)
                Slider(value = speed, onValueChange = { preview = it }, valueRange = 0.75f..2f, steps = 4,
                    onValueChangeFinished = {
                        preview?.let(controller::speed)
                        preview = null
                    },
                    modifier = Modifier.semantics { contentDescription = speedLabel })
            }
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
        key(sentence) {
            Text(sentence, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp / 3).dp)
                    .verticalScroll(rememberScrollState()).padding(12.dp))
        }
    }
}
