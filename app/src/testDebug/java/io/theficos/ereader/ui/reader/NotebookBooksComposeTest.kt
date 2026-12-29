package io.theficos.ereader.ui.reader

import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import io.theficos.ereader.data.ai.DiscussAnswer
import io.theficos.ereader.data.ai.DiscussLimits
import io.theficos.ereader.data.ai.DiscussRequest
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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

    @Test fun discussAcrossBooksKeepsFoldedPicksAndRequiresConsentForNotes() {
        val limits = MutableStateFlow<DiscussLimits?>(DiscussLimits(maxHighlights = 1))
        val requests = mutableListOf<DiscussRequest>()
        val discussion = HighlightsDiscussionViewModel(limits) { requests.add(it); DiscussAnswer("Answer") }
        rule.setContent {
            QuireTheme { NotebookScreen(listOf(first, second), "chat", { false }, {}, {}, discussion) }
        }
        rule.onNodeWithText("Think it through").performClick()
        rule.onNodeWithText("Letters").performClick()
        rule.onNodeWithText("Select").performClick()
        rule.onNodeWithText("Letters").performClick()
        rule.onNodeWithText("Poems").performClick()
        rule.onNodeWithText("Select").performClick()
        rule.onNodeWithText("Selected: 2").assertIsDisplayed()
        rule.onNodeWithText("Think it through").assertIsNotEnabled()
        rule.runOnIdle { limits.value = DiscussLimits(maxHighlights = 2) }
        rule.onNodeWithText("Think it through").performClick()
        rule.runOnIdle {
            assertEquals(listOf("Letters", "Poems"), discussion.state.value.passages.map { it.title })
            assertEquals(0, requests.size)
            discussion.ask("Compare")
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals(listOf(null, null), requests.single().highlights.map { it.note })
            discussion.startAgain()
            discussion.setIncludeNotes(true)
            discussion.ask("With notes")
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertEquals("needle", requests.last().highlights.last().note)
            limits.value = null
        }
        rule.onNodeWithText("Think it through").assertDoesNotExist()
        rule.runOnIdle { assertEquals(false, discussion.state.value.open) }
    }

    @Test fun reviewWithoutANoteGoesStraightToTheAnswerButtons() {
        show(first)
        rule.onNodeWithText("Review up to five passages").performClick()
        rule.onNodeWithText("First text").assertIsDisplayed()
        rule.onNodeWithText("Reveal note").assertDoesNotExist()
    }

    @Test fun anExportSurvivesAndroidRestartingTheScreenWhileTheFileIsChosen() {
        var requestCode = 0
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    requestCode = code
                }
            }
        }
        val rows = mutableStateOf(listOf(first, second))
        val restore = StateRestorationTester(rule)
        restore.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                QuireTheme { NotebookScreen(rows.value, "export", { false }, {}, {}) }
            }
        }
        rule.onNodeWithText("Export notebook").performClick()
        rule.onNodeWithText("Include private notes").performClick()
        rule.onNodeWithText("Markdown").performClick()

        rule.runOnIdle { rows.value = emptyList() } // a new process starts before the notebook has loaded
        restore.emulateSavedInstanceStateRestore()
        val uri = Uri.parse("content://test/notebook.md")
        val written = ByteArrayOutputStream()
        shadowOf(ApplicationProvider.getApplicationContext<Context>().contentResolver).registerOutputStream(uri, written)
        rule.runOnIdle { owner.activityResultRegistry.dispatchResult(requestCode, uri) }
        rule.runOnIdle { rows.value = listOf(first, second) }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Notebook exported").fetchSemanticsNodes().isNotEmpty() }
        val text = written.toString()
        assertTrue(text, "First text" in text && "Other text" in text && "needle" in text)
    }
}
