package io.theficos.ereader.ui.reader

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTextToSpeech

/** Keep speech completion under test control; the real adapter still receives Android callbacks. */
@Implements(TextToSpeech::class)
class ControlledSpeechShadow : ShadowTextToSpeech() {
    var utterance: String? = null
    var sentence: String? = null
    var speaks = 0
    @Implementation
    override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String?): Int {
        utterance = utteranceId; sentence = text.toString(); speaks++
        return TextToSpeech.SUCCESS
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, shadows = [ControlledSpeechShadow::class])
class ReadAloudControllerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var controller: ReadAloudController
    private lateinit var engine: ControlledSpeechShadow
    private fun voice(name: String, locale: Locale = Locale.US, network: Boolean = false, features: Set<String> = emptySet()) =
        Voice(name, locale, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, network, features)

    @Before fun setup() {
        ShadowTextToSpeech.addVoice(voice("local-us"))
        ShadowTextToSpeech.addVoice(voice("cloud", network = true))
        ShadowTextToSpeech.addVoice(voice("missing", features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)))
        ShadowTextToSpeech.addVoice(voice("local-fr", Locale.FRANCE))
        shadowOf(context.getSystemService(AudioManager::class.java)).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        controller = newController()
        load("First sentence. Second sentence!", "en-US")
    }

    private fun newController(): ReadAloudController {
        val created = ReadAloudController(context, Dispatchers.Unconfined)
        engine = Shadow.extract(ShadowTextToSpeech.getLastTextToSpeechInstance())
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        return created
    }

    private fun load(text: String?, language: String?, startAt: String? = null, progression: Double? = null) =
        runBlocking { controller.load(text, language, startAt, progression) }

    @After fun cleanup() { controller.close() }

    @Test fun `only installed offline voices for the chapter language can be selected`() {
        assertThat(controller.state.value.voices.map { it.id }).containsExactly("local-us")
        assertThat(controller.state.value.selectedVoice).isEqualTo("local-us")
        controller.voice("cloud")
        assertThat(controller.state.value.selectedVoice).isEqualTo("local-us")
        load("Bonjour.", "fr-FR")
        assertThat(controller.state.value.selectedVoice).isEqualTo("local-fr")
        load("Hallo.", "de-DE")
        assertThat(controller.state.value.ready).isFalse()
        assertThat(controller.state.value.unavailable).isTrue()
    }

    @Test fun `highlight follows actual speech callbacks and interrupted speech resumes the same sentence`() {
        controller.play()
        controller.play()
        assertThat(engine.speaks).isEqualTo(1)
        assertThat(controller.state.value.speaking).isFalse()
        val first = engine.utterance
        engine.utteranceProgressListener.onStart(first)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(controller.state.value.speaking).isTrue()
        assertThat(controller.state.value.sentence).isEqualTo("First sentence.")
        engine.utteranceProgressListener.onDone(first)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(controller.state.value.sentence).isEqualTo("Second sentence!")
        val second = engine.utterance
        engine.utteranceProgressListener.onStart(second)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(controller.state.value.speaking).isTrue()
        controller.interrupt()
        assertThat(controller.state.value.playing).isFalse()
        assertThat(controller.state.value.speaking).isFalse()
        assertThat(controller.state.value.interrupted).isTrue()
        // A callback already queued by the old utterance cannot restart or highlight it.
        engine.utteranceProgressListener.onDone(second)
        shadowOf(Looper.getMainLooper()).idle()
        controller.play()
        assertThat(engine.sentence).isEqualTo("Second sentence!")
        assertThat(engine.utterance).isNotEqualTo(second)
    }

    @Test fun `chapter unload and shutdown invalidate old callbacks and never autoplay another chapter`() {
        controller.play()
        val old = engine.utterance
        controller.unload()
        assertThat(controller.state.value.ready).isFalse()
        assertThat(controller.state.value.sentence).isEmpty()
        engine.utteranceProgressListener.onStart(old)
        engine.utteranceProgressListener.onDone(old)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(controller.state.value.speaking).isFalse()
        load("New chapter.", "en-US")
        assertThat(controller.state.value.playing).isFalse()
        assertThat(engine.speaks).isEqualTo(1)
        controller.close()
        controller.play()
        assertThat(engine.speaks).isEqualTo(1)
        assertThat(engine.isShutdown).isTrue()
    }

    @Test fun `audio focus denial leaves playback paused and gives an explicit interruption state`() {
        shadowOf(context.getSystemService(AudioManager::class.java)).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        controller.play()
        assertThat(controller.state.value.playing).isFalse()
        assertThat(controller.state.value.interrupted).isTrue()
        assertThat(engine.speaks).isEqualTo(0)
    }

    @Test fun `text and engine failures remain distinct across chapter changes and retry`() {
        load("", "en-US")
        assertThat(controller.state.value.problem).isEqualTo(SpeechProblem.EMPTY)
        load(null, "en-US")
        assertThat(controller.state.value.problem).isEqualTo(SpeechProblem.READ_FAILED)
        load("Bonjour.", "zz")
        assertThat(controller.state.value.problem).isEqualTo(SpeechProblem.NO_VOICE)
        engine.onInitListener.onInit(TextToSpeech.ERROR)
        shadowOf(Looper.getMainLooper()).idle()
        load("Next chapter.", "en-US")
        assertThat(controller.state.value.problem).isEqualTo(SpeechProblem.ENGINE)
        assertThat(controller.state.value.ready).isFalse()
        controller.retryEngine()
        assertThat(engine.isShutdown).isTrue()
        val second = Shadow.extract<ControlledSpeechShadow>(ShadowTextToSpeech.getLastTextToSpeechInstance())
        second.onInitListener.onInit(TextToSpeech.SUCCESS)
        engine.onInitListener.onInit(TextToSpeech.ERROR)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(controller.state.value.ready).isTrue()
        assertThat(second.speaks).isEqualTo(0)
        controller.play()
        assertThat(second.sentence).isEqualTo("Next chapter.")
        assertThat(second.speaks).isEqualTo(1)
    }

    @Test fun `committing a speed after interruption preserves the explicit pause`() {
        controller.play()
        controller.interrupt()
        controller.speed(1.75f)
        assertThat(controller.state.value.speed).isEqualTo(1.75f)
        assertThat(controller.state.value.interrupted).isTrue()
        assertThat(controller.state.value.playing).isFalse()
        assertThat(engine.speaks).isEqualTo(1)
    }

    @Test fun `speed and a voice for each language are remembered`() {
        ShadowTextToSpeech.addVoice(voice("second-us"))
        ShadowTextToSpeech.addVoice(voice("second-fr", Locale.FRANCE))
        load("One.", "en-US")
        controller.voice("second-us")
        load("Un.", "fr-FR")
        controller.voice("second-fr")
        controller.speed(1.5f)
        controller.close()

        controller = newController()
        load("Two.", "en-US")
        assertThat(controller.state.value.speed).isEqualTo(1.5f)
        assertThat(controller.state.value.selectedVoice).isEqualTo("second-us")
        load("Deux.", "fr-FR")
        assertThat(controller.state.value.selectedVoice).isEqualTo("second-fr")
    }

    @Test fun `choosing a voice keeps speech going only when it was going`() {
        controller.voice("local-us")
        assertThat(controller.state.value.playing).isFalse()
        controller.play()
        controller.voice("local-us")
        assertThat(controller.state.value.playing).isTrue()
        assertThat(engine.sentence).isEqualTo("First sentence.")
        assertThat(engine.speaks).isEqualTo(2)
    }

    @Test fun `speech starts at the sentence where the page begins`() {
        load("A start. The page opens here,\n  with a long line. The end.", "en-US", startAt = "opens here, with a long line. The end.")
        controller.play()
        assertThat(engine.sentence).startsWith("The page opens here")
    }

    @Test fun `a repeated line is resolved by the place in the chapter and an unknown one starts at the top`() {
        val sentences = listOf("Yes.", "A long part of the chapter.", "Yes.", "Another long part.", "Yes.")
        assertThat(sentenceAt(sentences, "Yes.", 0.0)).isEqualTo(0)
        assertThat(sentenceAt(sentences, "yes.", 0.55)).isEqualTo(2)
        assertThat(sentenceAt(sentences, "Yes.", 1.0)).isEqualTo(4)
        assertThat(sentenceAt(sentences, "Not in the chapter", 1.0)).isEqualTo(0)
        assertThat(sentenceAt(sentences, null, 1.0)).isEqualTo(0)
    }

    @Test fun `a chapter that finishes splitting after the next one was asked for is dropped`() = runTest {
        controller.close()
        controller = ReadAloudController(context, StandardTestDispatcher(testScheduler))
        val late = launch(start = CoroutineStart.UNDISPATCHED) { controller.load("Old chapter.", "en-US") }
        controller.unload()
        runCurrent()
        assertThat(late.isCompleted).isTrue()
        assertThat(controller.state.value.sentence).isEmpty()
    }
}
