package io.theficos.ereader.ui.reader

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.core.model.HighlightColour
import io.theficos.ereader.ui.theme.QuireTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "w360dp-h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotebookBooksComposeTest {
    @get:Rule val rule = createComposeRule()

    private val first = Highlight("a", DocumentIdentity(contentHash = "a"), "loc", "First text",
        HighlightColour.YELLOW, "Letters", "Ada", 1, 1)
    private val second = first.copy(id = "b", identity = DocumentIdentity(contentHash = "b"),
        bookTitle = "Poems", text = "Other text", comment = "needle")
    private val third = first.copy(id = "c", text = "Last text")

    private fun show(vararg rows: Highlight) {
        rule.setContent {
            QuireTheme { NotebookScreen(rows.toList(), "test", { false }, {}, {}) }
        }
    }

    @Test fun searchTemporarilyOpensMatchesAndRestoresFolds() {
        show(first, second, third)
        rule.onNodeWithText("2 passages").assertIsDisplayed()
        rule.onNodeWithText("First text").assertDoesNotExist()
        rule.onNodeWithText("Letters").performClick()
        rule.onNodeWithText("Last text").assertIsDisplayed()
        rule.onNodeWithText("Other text").assertDoesNotExist()
        rule.onNode(hasSetTextAction()).performTextInput("needle")
        rule.onNodeWithText("Other text").assertIsDisplayed()
        rule.onNodeWithText("Letters").assertDoesNotExist()
        rule.onNodeWithContentDescription("Clear").performClick()
        rule.onNodeWithText("First text").assertIsDisplayed()
        rule.onNodeWithText("Other text").assertDoesNotExist()
        rule.onNodeWithText("Expand all").performClick()
        rule.onNodeWithText("Other text").assertIsDisplayed()
        rule.onNodeWithText("Collapse all").performClick()
        rule.onNodeWithText("Last text").assertDoesNotExist()
        rule.onNodeWithText("Other text").assertDoesNotExist()
    }

    @Test fun loneBookStartsOpenAndFoldingKeepsExportSelection() {
        show(first, third, second.copy(deletedAt = 3))
        rule.onNodeWithText("First text").assertIsDisplayed()
        rule.onNodeWithText("Export notebook").performClick()
        rule.onNodeWithText("Select all shown passages in this book").performClick()
        rule.onNodeWithText("Letters").performClick()
        rule.onNodeWithText("First text").assertDoesNotExist()
        rule.onNodeWithText("2 passages · Selected: 2").assertIsDisplayed()
    }
}
