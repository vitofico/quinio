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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ReadAloudState(
    val ready: Boolean = false, val playing: Boolean = false, val unavailable: Boolean = false,
    val sentence: String = "", val speed: Float = 1f,
)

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

/** A foreground-only chapter prototype. Only installed voices declaring offline support are used. */
internal class ReadAloudController(context: Context) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change -> if (change != AudioManager.AUDIOFOCUS_GAIN) pause() }.build()
    private val _state = MutableStateFlow(ReadAloudState())
    val state = _state.asStateFlow()
    private var engine: TextToSpeech? = null
    private var initialized = false
    private var closed = false
    private var locale = Locale.getDefault()
    private var sentences = emptyList<String>()
    private var index = 0
    private var generation = 0

    init {
        engine = TextToSpeech(app) { status -> handler.post {
            if (!closed) {
                initialized = status == TextToSpeech.SUCCESS
                if (initialized) chooseVoice() else _state.value = _state.value.copy(unavailable = true)
            }
        } }
        engine?.setAudioAttributes(attributes)
        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { handler.post {
                if (!closed && id == "$generation:$index" && _state.value.playing) {
                    index++
                    if (index >= sentences.size) { pause(); index = 0 }
                    else speakSentence()
                }
            } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { handler.post { if (!closed && id == "$generation:$index") { pause(); _state.value = _state.value.copy(unavailable = true) } } }
        })
    }

    fun load(text: String, language: String?) {
        pause()
        locale = language?.let(Locale::forLanguageTag)?.takeUnless { it.language.isBlank() } ?: Locale.getDefault()
        sentences = speechSentences(text, locale)
        index = 0
        chooseVoice()
    }

    private fun chooseVoice() {
        if (!initialized || closed) return
        val voice = engine?.voices?.filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features && it.locale.language == locale.language }
            ?.sortedWith(compareByDescending<android.speech.tts.Voice> { it.locale == locale }.thenBy { it.name })?.firstOrNull()
        val selected = voice != null && engine?.setVoice(voice) == TextToSpeech.SUCCESS
        _state.value = _state.value.copy(ready = selected && sentences.isNotEmpty(), unavailable = !selected || sentences.isEmpty(), sentence = sentences.getOrNull(index).orEmpty())
    }

    fun play() {
        if (closed || !_state.value.ready || audio?.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        _state.value = _state.value.copy(playing = true)
        speakSentence()
    }

    fun pause() {
        generation++
        engine?.stop()
        audio?.abandonAudioFocusRequest(focus)
        _state.value = _state.value.copy(playing = false)
    }

    fun speed(value: Float) {
        val wasPlaying = _state.value.playing
        pause()
        _state.value = _state.value.copy(speed = value.coerceIn(0.75f, 2f))
        if (wasPlaying) play()
    }

    private fun speakSentence() {
        val sentence = sentences.getOrNull(index) ?: return
        _state.value = _state.value.copy(sentence = sentence)
        engine?.setSpeechRate(_state.value.speed)
        if (engine?.speak(sentence, TextToSpeech.QUEUE_FLUSH, null, "$generation:$index") != TextToSpeech.SUCCESS) {
            pause(); _state.value = _state.value.copy(unavailable = true)
        }
    }

    fun close() { closed = true; pause(); engine?.shutdown(); engine = null }
}
