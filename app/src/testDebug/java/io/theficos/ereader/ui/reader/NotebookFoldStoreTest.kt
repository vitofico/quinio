package io.theficos.ereader.ui.reader

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.core.model.HighlightColour
import io.theficos.ereader.ui.theme.QuireTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotebookFoldStoreTest {
    @get:Rule val rule = createComposeRule()

    @Test fun explicitCollapseSurvivesReopeningWithoutChangingAnotherOwner() {
        val context = RuntimeEnvironment.getApplication()
        NotebookFoldStore(context, "alice").save(emptySet())
        assertThat(NotebookFoldStore(context, "alice").read()).isEmpty()
        assertThat(NotebookFoldStore(context, "bob").read()).isNull()
    }

    @Test fun reopeningRestoresBrowsingFoldsEvenAfterChangingFoldsDuringSearch() {
        val first = Highlight("a", DocumentIdentity(contentHash = "a"), "loc", "First text",
            HighlightColour.YELLOW, "Letters", "Ada", 1, 1)
        val other = first.copy(id = "b", identity = DocumentIdentity(contentHash = "b"),
            bookTitle = "Poems", text = "Other text")
        val owner = mutableStateOf("reader")
        rule.setContent {
            key(owner.value) {
                QuireTheme { NotebookScreen(listOf(first, other), owner.value, { false }, {}, {}) }
            }
        }
        rule.onNodeWithText("Letters").performClick()
        rule.onNodeWithText("First text").assertIsDisplayed()
        rule.onNode(hasSetTextAction()).performTextInput("text")
        rule.onNodeWithText("Other text").assertIsDisplayed()
        rule.onNodeWithText("Letters").performClick()
        rule.onNodeWithText("First text").assertDoesNotExist()
        rule.runOnIdle { owner.value = "guest" }
        rule.onNodeWithText("First text").assertDoesNotExist()
        rule.onNodeWithText("Other text").assertDoesNotExist()
        rule.runOnIdle { owner.value = "reader" }
        rule.onNodeWithText("First text").assertIsDisplayed()
        rule.onNodeWithText("Other text").assertDoesNotExist()
    }
}
