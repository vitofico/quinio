package io.theficos.ereader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A quick tap on the page slider has to seek to where it landed.
 *
 * Under Compose foundation 1.7, Material3's slider noted where the finger went down in a task it
 * queued on the main thread. When the finger came up before that task ran, as a fast tap on a
 * reader still busy laying out a chapter does, the slider reported 0 and the book jumped to its
 * cover. Foundation 1.8 notes the press at once. The test injects the tap's down and up back to
 * back, with nothing run in between, which is the order that went wrong.
 *
 * The rule's default dispatcher runs a launched task on the spot, which hides the bug: this test
 * passed on foundation 1.7 until it got [StandardTestDispatcher], which queues tasks the way the
 * main thread does. With it, 1.7 fails here with the reported 0.0.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ReaderBottomBarTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val composeRule = createComposeRule(effectContext = StandardTestDispatcher())

    private fun show(onPageTap: () -> Unit = {}) = composeRule.setContent {
        MaterialTheme {
            Box {
                Box(Modifier.matchParentSize().clickable(onClick = onPageTap))
                ReaderBottomBar(visible = true, chapterTitle = "Chapter 1", percent = 0.1, enabled = true, isDragging = false,
                    locationIndex = 1, locationTotal = 10, onSeekChange = {}, onSeekFinished = {})
            }
        }
    }

    @Test fun `a tap on the bar's text does not reach the page underneath`() {
        var pageTaps = 0
        show(onPageTap = { pageTaps++ })
        composeRule.onNodeWithText("10%", useUnmergedTree = true).performTouchInput { click() }
        composeRule.waitForIdle()
        assertThat(pageTaps).isEqualTo(0)
    }

    @Test fun `the slider says what it moves and where the reader is`() {
        show()
        composeRule.onNodeWithContentDescription("Position in book")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "10%, Chapter 1"))
    }

    @Test fun `a quick tap on the slider seeks to where it landed, not to the start`() {
        val seeks = mutableListOf<Double>()
        var finished = 0
        composeRule.setContent {
            MaterialTheme {
                ReaderBottomBar(
                    visible = true,
                    chapterTitle = "Chapter 1",
                    percent = 0.1,
                    enabled = true,
                    isDragging = false,
                    locationIndex = 1,
                    locationTotal = 10,
                    onSeekChange = { seeks += it },
                    onSeekFinished = { finished++ },
                )
            }
        }

        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performTouchInput {
                down(percentOffset(0.5f, 0.5f))
                up()
            }
        composeRule.waitForIdle()

        assertThat(finished).isEqualTo(1)
        assertThat(seeks).isNotEmpty()
        seeks.forEach { assertThat(it).isWithin(0.05).of(0.5) }
    }

    @Test fun `a message stays clear of the slider`() {
        val snackbar = SnackbarHostState()
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    ReaderBottomArea(snackbar, clearNavigationBar = false, Modifier.align(Alignment.BottomCenter)) {
                        ReaderBottomBar(visible = true, chapterTitle = "Chapter 1", percent = 0.1, enabled = true, isDragging = false,
                            locationIndex = 1, locationTotal = 10, onSeekChange = {}, onSeekFinished = {})
                    }
                }
                LaunchedEffect(Unit) { snackbar.showSnackbar("Moved", "Return") }
            }
        }
        composeRule.waitUntil { snackbar.currentSnackbarData != null }
        val message = composeRule.onNodeWithText("Return").getUnclippedBoundsInRoot()
        val slider = composeRule.onNodeWithContentDescription("Position in book").getUnclippedBoundsInRoot()
        assertThat(message.bottom.value).isAtMost(slider.top.value)
    }

    @Test fun `a book that does not open offers another try only where that can help, and always a way back`() {
        var error by mutableStateOf<ReaderUiState.Error?>(null)
        var retries = 0
        var backs = 0
        composeRule.setContent { MaterialTheme { ReaderNotOpen(error, { retries++ }, { backs++ }) } }
        composeRule.onNodeWithText("Back").performClick()
        composeRule.runOnIdle { error = ReaderUiState.Error(uiText(R.string.common_failed_to_open_book)) }
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.onNodeWithText("Back").performClick()
        composeRule.runOnIdle {
            assertThat(retries to backs).isEqualTo(1 to 2)
            error = ReaderUiState.Error(uiText(R.string.reader_account_changed), canRetry = false)
        }
        composeRule.onNodeWithText("Retry").assertDoesNotExist()
        composeRule.onNodeWithText("Back").assertExists()
    }
}
