package io.theficos.ereader.ui.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SpokenSentenceTest {
    @get:Rule val compose = createComposeRule()
    @Test fun `current sentence is visible and marked speaking only while Android reports speech`() {
        val speaking = mutableStateOf(false)
        compose.setContent { MaterialTheme { SpokenSentence("The letter remained unopened.", speaking.value) } }
        compose.onNodeWithText("The letter remained unopened.").assertIsDisplayed()
        compose.onNodeWithTag("reader_spoken_sentence").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
        compose.runOnIdle { speaking.value = true }
        compose.onNodeWithTag("reader_spoken_sentence").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Speaking this sentence"))
        compose.runOnIdle { speaking.value = false }
        compose.onNodeWithTag("reader_spoken_sentence").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }
}
