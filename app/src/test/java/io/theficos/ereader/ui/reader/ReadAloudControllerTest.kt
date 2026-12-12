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
        controller = ReadAloudController(context)
        engine = Shadow.extract(ShadowTextToSpeech.getLastTextToSpeechInstance())
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        controller.load("First sentence. Second sentence!", "en-US")
    }

    @After fun cleanup() { controller.close() }

    @Test fun `only installed offline voices for the chapter language can be selected`() {
        assertThat(controller.state.value.voices.map { it.id }).containsExactly("local-us")
        assertThat(controller.state.value.selectedVoice).isEqualTo("local-us")
        controller.voice("cloud")
        assertThat(controller.state.value.selectedVoice).isEqualTo("local-us")
        controller.load("Bonjour.", "fr-FR")
        assertThat(controller.state.value.selectedVoice).isEqualTo("local-fr")
        controller.load("Hallo.", "de-DE")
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
        controller.load("New chapter.", "en-US")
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
        controller.load("", "en-US")
        assertThat(controller.state.value.problem).isEqualTo(SpeechProblem.EMPTY)
        controller.load(null, "en-US")
        assertThat(controller.state.value.problem).isEqualTo(SpeechProblem.READ_FAILED)
        controller.load("Bonjour.", "zz")
        assertThat(controller.state.value.problem).isEqualTo(SpeechProblem.NO_VOICE)
        engine.onInitListener.onInit(TextToSpeech.ERROR)
        shadowOf(Looper.getMainLooper()).idle()
        controller.load("Next chapter.", "en-US")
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
}
