package io.theficos.ereader.ui.reader

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal data class SpeechVoiceChoice(val id: String, val language: String)
internal enum class SpeechProblem { ENGINE, NO_VOICE, EMPTY, READ_FAILED }
internal data class ReadAloudState(
    val ready: Boolean = false, val playing: Boolean = false, val problem: SpeechProblem? = null,
    val sentence: String = "", val speed: Float = 1f, val speaking: Boolean = false,
    val interrupted: Boolean = false, val voices: List<SpeechVoiceChoice> = emptyList(),
    val selectedVoice: String? = null,
) {
    val unavailable: Boolean get() = problem != null
}

internal fun offlineSpeechVoices(voices: Set<android.speech.tts.Voice>, locale: Locale) = voices
    .filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features && it.locale.language == locale.language }
    .sortedWith(compareByDescending<android.speech.tts.Voice> { it.locale == locale }.thenByDescending { it.quality }.thenBy { it.name })

internal fun speechSentences(text: String, locale: Locale): List<String> {
    val iterator = BreakIterator.getSentenceInstance(locale).apply { setText(text) }
    val parts = mutableListOf<String>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        // Some books have extraordinarily long sentences; keep every utterance below platform limits.
        val sentence = text.substring(start, end).trim()
        var cursor = 0
        while (cursor < sentence.length) {
            var limit = minOf(cursor + 2000, sentence.length)
            if (limit < sentence.length && Character.isHighSurrogate(sentence[limit - 1]) && Character.isLowSurrogate(sentence[limit])) limit--
            sentence.substring(cursor, limit).takeIf { it.isNotBlank() }?.let(parts::add)
            cursor = limit
        }
        start = end; end = iterator.next()
    }
    return parts
}

private val blankRun = Regex("\\s+")

/**
 * The sentence where the page begins: the one holding the start of [quote], the page's first
 * paragraph. A short line can stand in several places, so the one nearest [progression] through
 * the chapter wins. The first sentence when the quote is not found.
 */
internal fun sentenceAt(sentences: List<String>, quote: String?, progression: Double?): Int {
    val wanted = quote?.trim()?.replace(blankRun, " ")?.take(60)?.takeIf { it.isNotEmpty() } ?: return 0
    val starts = IntArray(sentences.size)
    val text = buildString {
        sentences.forEachIndexed { i, sentence ->
            if (i > 0) append(' ')
            starts[i] = length
            append(sentence.replace(blankRun, " "))
        }
    }
    val page = (progression ?: 0.0) * text.length
    val found = generateSequence(text.indexOf(wanted, ignoreCase = true)) { text.indexOf(wanted, it + 1, ignoreCase = true) }
        .takeWhile { it >= 0 }
        .minByOrNull { abs(it - page) } ?: return 0
    return starts.indexOfLast { it <= found }
}

/** A foreground-only chapter prototype. Only installed voices declaring offline support are used. */
internal class ReadAloudController(context: Context, private val background: CoroutineDispatcher = Dispatchers.Default) {
    private val app = context.applicationContext
    private val choices = app.getSharedPreferences("read_aloud", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val _state = MutableStateFlow(ReadAloudState(speed = choices.getFloat("speed", 1f)))
    val state = _state.asStateFlow()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change -> if (change != AudioManager.AUDIOFOCUS_GAIN && _state.value.playing) interrupt() }.build()
    private var engine: TextToSpeech? = null
    private var initialized = false
    private var closed = false
    private var locale = Locale.getDefault()
    private var sourceLoaded = false
    private var sentences = emptyList<String>()
    private var index = 0
    private var generation = 0
    private var loads = 0

    private var engineFailed = false
    private var engineGeneration = 0
    private var textProblem: SpeechProblem? = null

    init { startEngine() }

    private fun startEngine() {
        val token = ++engineGeneration
        engine = try {
            TextToSpeech(app) { status -> handler.post {
                if (!closed && token == engineGeneration) {
                    initialized = status == TextToSpeech.SUCCESS
                    engineFailed = !initialized
                    chooseVoice()
                }
            } }
        } catch (_: RuntimeException) {
            engineFailed = true
            chooseVoice()
            return
        }
        engine?.setAudioAttributes(attributes)
        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { handler.post {
                if (!closed && id == "$generation:$index" && _state.value.playing) _state.value = _state.value.copy(speaking = true)
            } }
            override fun onDone(id: String?) { handler.post {
                if (!closed && id == "$generation:$index" && _state.value.playing) {
                    _state.value = _state.value.copy(speaking = false)
                    index++
                    if (index >= sentences.size) { pause(); index = 0 }
                    else speakSentence()
                }
            } }
            override fun onStop(id: String?, interrupted: Boolean) { handler.post {
                if (!closed && id == "$generation:$index" && _state.value.playing) interrupt()
            } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { handler.post { if (!closed && id == "$generation:$index") { engineError() } } }
        })
    }

    private fun engineError() {
        pause()
        initialized = false
        engineFailed = true
        chooseVoice()
    }

    fun retryEngine() {
        if (closed) return
        pause()
        runCatching { engine?.shutdown() }
        engine = null
        initialized = false
        engineFailed = false
        chooseVoice()
        startEngine()
    }

    fun unload() {
        pause()
        loads++
        sourceLoaded = false
        sentences = emptyList()
        index = 0
        textProblem = null
        _state.value = _state.value.copy(ready = false, problem = if (engineFailed) SpeechProblem.ENGINE else null, sentence = "")
    }

    /** A converted book can be one resource of over a million characters, so it is split in the background. */
    suspend fun load(text: String?, language: String?, startAt: String? = null, progression: Double? = null) {
        unload()
        val load = loads
        val spoken = language?.let(Locale::forLanguageTag)?.takeUnless { it.language.isBlank() } ?: Locale.getDefault()
        val (split, start) = withContext(background) {
            speechSentences(text.orEmpty(), spoken).let { it to sentenceAt(it, startAt, progression) }
        }
        if (closed || load != loads) return
        locale = spoken
        sourceLoaded = true
        sentences = split
        textProblem = when {
            text == null -> SpeechProblem.READ_FAILED
            sentences.isEmpty() -> SpeechProblem.EMPTY
            else -> null
        }
        index = start
        chooseVoice()
    }

    private fun chooseVoice() {
        if (closed) return
        if (!initialized || !sourceLoaded || textProblem != null) {
            _state.value = _state.value.copy(
                ready = false, voices = emptyList(), sentence = sentences.getOrNull(index).orEmpty(),
                problem = textProblem ?: if (engineFailed) SpeechProblem.ENGINE else null,
            )
            return
        }
        val voices = runCatching { offlineSpeechVoices(engine?.voices.orEmpty(), locale) }.getOrElse {
            engineError()
            return
        }
        val chosen = choices.getString(voiceKey(), null)
        val selected = voices.firstOrNull { it.name == chosen } ?: voices.firstOrNull()
        val accepted = selected != null && runCatching { engine?.setVoice(selected) }.getOrNull() == TextToSpeech.SUCCESS
        _state.value = _state.value.copy(
            ready = accepted,
            problem = when {
                accepted -> null
                selected == null -> SpeechProblem.NO_VOICE
                else -> SpeechProblem.ENGINE
            },
            sentence = sentences.getOrNull(index).orEmpty(), voices = voices.map { SpeechVoiceChoice(it.name, it.locale.toLanguageTag()) },
            selectedVoice = selected?.name,
        )
    }

    /** A voice speaks one language, so the choice is kept for each. */
    private fun voiceKey() = "voice:${locale.language}"

    fun voice(id: String) {
        if (closed || !initialized) return
        val choice = runCatching { offlineSpeechVoices(engine?.voices.orEmpty(), locale).firstOrNull { it.name == id } }.getOrNull() ?: return
        val wasPlaying = _state.value.playing
        pause()
        val accepted = runCatching { engine?.setVoice(choice) }.getOrNull() == TextToSpeech.SUCCESS
        _state.value = _state.value.copy(selectedVoice = if (accepted) id else null, ready = accepted && sentences.isNotEmpty(), problem = if (accepted) null else SpeechProblem.ENGINE)
        if (accepted) choices.edit().putString(voiceKey(), id).apply()
        if (wasPlaying) play()
    }

    fun play() {
        if (closed || !_state.value.ready || _state.value.playing) return
        if (audio?.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            _state.value = _state.value.copy(interrupted = true)
            return
        }
        _state.value = _state.value.copy(playing = true, interrupted = false)
        speakSentence()
    }

    fun pause() {
        generation++
        runCatching { engine?.stop() }
        audio?.abandonAudioFocusRequest(focus)
        _state.value = _state.value.copy(playing = false, speaking = false, interrupted = false)
    }

    fun interrupt() {
        if (!_state.value.playing) return
        pause()
        _state.value = _state.value.copy(interrupted = true)
    }

    fun speed(value: Float) {
        val speed = value.coerceIn(0.75f, 2f)
        if (speed == _state.value.speed) return
        val wasPlaying = _state.value.playing
        if (wasPlaying) pause()
        _state.value = _state.value.copy(speed = speed)
        choices.edit().putFloat("speed", speed).apply()
        if (wasPlaying) play()
    }

    private fun speakSentence() {
        val sentence = sentences.getOrNull(index) ?: return
        _state.value = _state.value.copy(sentence = sentence, speaking = false)
        val result = runCatching {
            engine?.setSpeechRate(_state.value.speed)
            engine?.speak(sentence, TextToSpeech.QUEUE_FLUSH, null, "$generation:$index")
        }.getOrNull()
        if (result != TextToSpeech.SUCCESS) {
            engineError()
        }
    }

    fun close() { closed = true; pause(); runCatching { engine?.shutdown() }; engine = null }
}
