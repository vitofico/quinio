package io.theficos.ereader.ui.reader

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTextToSpeech

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ReadAloudAccountChangeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `changing accounts cancels a delayed section move and loads a fresh usable speech sheet`() {
        val owner = mutableStateOf("a")
        val lateMove = CompletableDeferred<Boolean>()
        val loaded = java.util.concurrent.CopyOnWriteArrayList<String>()
        val started = java.util.concurrent.atomic.AtomicBoolean(false)
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        compose.setContent {
            val account = owner.value
            MaterialTheme {
                ReadAloudSheet(
                    chapterKey = "same-section", accountScope = account,
                    load = { loaded += account; ChapterSpeech("Text belonging to $account.", "en-US") },
                    moveSection = {
                        started.set(true)
                        try { lateMove.await() } finally { cancelled.set(true) }
                    },
                    onDismiss = {},
                )
            }
        }
        compose.runOnIdle { assertThat(loaded).containsExactly("a") }
        val previousEngine = ShadowTextToSpeech.getLastTextToSpeechInstance()
        compose.onNodeWithText("Next section").performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertThat(started.get()).isTrue() }
        compose.runOnIdle { owner.value = "b" }
        compose.runOnIdle {
            assertThat(loaded).containsExactly("a", "b").inOrder()
            assertThat(cancelled.get()).isTrue()
        }
        compose.onNodeWithText("Next section").performScrollTo().assertIsEnabled()
        assertThat(Shadow.extract<ShadowTextToSpeech>(previousEngine).isShutdown).isTrue()
        assertThat(ShadowTextToSpeech.getLastTextToSpeechInstance()).isNotSameInstanceAs(previousEngine)
        // Completing A's old operation cannot rerun A's load or keep B in its moving state.
        compose.runOnIdle { lateMove.complete(true) }
        compose.waitForIdle()
        assertThat(loaded).containsExactly("a", "b").inOrder()
        compose.onNodeWithText("Next section").assertIsEnabled()
    }

    @Test fun `a denied move does not reload and a chapter change loads once`() {
        var loads = 0
        val chapter = mutableStateOf("one")
        compose.setContent {
            MaterialTheme {
                ReadAloudSheet(
                    chapterKey = chapter.value,
                    load = { loads++; ChapterSpeech("Sentence $loads.", "en-US") },
                    moveSection = { false },
                    onDismiss = {},
                )
            }
        }
        // The chapter is split in the background; a move before it is ready does load it again.
        compose.waitUntil { compose.onAllNodesWithText("Sentence 1.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Next section").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertThat(loads).isEqualTo(1)
            chapter.value = "two"
        }
        compose.runOnIdle { assertThat(loads).isEqualTo(2) }
    }

    @Test @Config(shadows = [ControlledSpeechShadow::class])
    fun `the screen stays on while speech plays and only then`() {
        ShadowTextToSpeech.addVoice(Voice("local-us", Locale.US, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, emptySet()))
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            MaterialTheme { ReadAloudSheet("one", load = { ChapterSpeech("A sentence.", "en-US") }, onDismiss = {}) }
        }
        compose.runOnIdle {
            Shadow.extract<ShadowTextToSpeech>(ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(TextToSpeech.SUCCESS)
        }
        compose.waitUntil { compose.onAllNodes(hasText("Play / resume sentence") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        assertThat(view.keepScreenOn).isFalse()
        compose.onNodeWithText("Play / resume sentence").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertThat(view.keepScreenOn).isTrue() }
        compose.onNodeWithText("Pause").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertThat(view.keepScreenOn).isFalse() }
    }
}
