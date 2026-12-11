package io.theficos.ereader.ui.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.google.common.truth.Truth.assertThat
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
                    load = { loaded += account; "Text belonging to $account." to "en-US" },
                    moveSection = {
                        started.set(true)
                        try { lateMove.await() } finally { cancelled.set(true) }
                    },
                    onDismiss = {},
                )
            }
        }
        compose.waitUntil { loaded == listOf("a") }
        val previousEngine = ShadowTextToSpeech.getLastTextToSpeechInstance()
        compose.onNodeWithText("Next section").performScrollTo().performClick()
        compose.waitUntil { started.get() }
        compose.runOnIdle { owner.value = "b" }
        compose.waitUntil { loaded == listOf("a", "b") && cancelled.get() }
        compose.onNodeWithText("Next section").performScrollTo().assertIsEnabled()
        assertThat(Shadow.extract<ShadowTextToSpeech>(previousEngine).isShutdown).isTrue()
        assertThat(ShadowTextToSpeech.getLastTextToSpeechInstance()).isNotSameInstanceAs(previousEngine)
        // Completing A's old operation cannot rerun A's load or keep B in its moving state.
        compose.runOnIdle { lateMove.complete(true) }
        compose.waitForIdle()
        assertThat(loaded).containsExactly("a", "b").inOrder()
        compose.onNodeWithText("Next section").assertIsEnabled()
    }
}
