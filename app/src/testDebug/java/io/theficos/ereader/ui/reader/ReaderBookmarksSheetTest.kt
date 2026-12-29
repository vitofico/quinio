package io.theficos.ereader.ui.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.reader.ProgressTracker
import io.theficos.ereader.reader.ReaderPlace
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "w400dp-h900dp")
class ReaderBookmarksSheetTest {
    @get:Rule val compose = createComposeRule()

    private fun at(chapter: String, progression: Double) = Locator(Url("$chapter.xhtml")!!, MediaType.XHTML, title = chapter,
        locations = Locator.Locations(totalProgression = progression))
    private fun place(name: String, at: Locator) = ReaderPlace(name, name, ProgressTracker.serialize(at))

    private var places by mutableStateOf(emptyList<ReaderPlace>())
    private var failed by mutableStateOf(false)
    private val saves = mutableListOf<Pair<String, ReaderPlace?>>()
    private val restored = mutableListOf<ReaderPlace>()

    private fun show(current: Locator?) = compose.setContent {
        MaterialTheme {
            ReaderBookmarksSheet(places, false, failed, "reader", current,
                onSave = { name, existing -> saves += name to existing },
                onRemove = { id -> places = places.filterNot { it.id == id } },
                onRestore = { restored += it }, onJump = { false }, onDismiss = {})
        }
    }
    private fun tap(label: String) = compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)

    @Test fun `bookmarks follow the book and one without a position stays last`() {
        val late = place("Late", at("Three", 0.8))
        val early = place("Early", at("One", 0.1))
        val broken = ReaderPlace("broken", "Broken", "not a position")
        assertThat(placesInBookOrder(listOf(late, broken, early)).map { it.place }).containsExactly(early, late, broken).inOrder()
        places = listOf(late, early)
        show(null)
        compose.onNodeWithText("Three · 80%").assertExists()
        compose.onNodeWithText("Bookmark this position").assertIsNotEnabled()
    }

    @Test fun `a page is bookmarked without typing a name, once`() {
        val here = at("Two", 0.42)
        show(here)
        tap("Bookmark this position")
        assertThat(saves).containsExactly("Two · 42%" to null)
        compose.runOnIdle { places = listOf(place("Two · 42%", here)) }
        compose.onNodeWithText("Bookmark this position").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("The letter")
        compose.onNodeWithText("Bookmark this position").assertIsEnabled()
    }

    @Test fun `a typed name stays after a failure and clears once saved`() {
        show(at("Two", 0.42))
        compose.onNode(hasSetTextAction()).performTextReplacement("The letter")
        tap("Bookmark this position")
        compose.runOnIdle { failed = true }
        compose.onNode(hasSetTextAction() and hasText("The letter")).assertExists()
        compose.runOnIdle { failed = false }
        tap("Bookmark this position")
        compose.runOnIdle { places = listOf(place("The letter", at("Two", 0.42))) }
        compose.onAllNodes(hasSetTextAction() and hasText("The letter")).assertCountEquals(0)
    }

    @Test fun `a removed bookmark can be put back`() {
        val kept = place("Kept", at("One", 0.1))
        places = listOf(kept)
        show(null)
        compose.onAllNodesWithText("Delete").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Bookmark removed").assertExists()
        tap("Undo")
        compose.runOnIdle { assertThat(restored).containsExactly(kept) }
    }

    @Test fun `a bookmark that cannot be opened says so and the sheet stays`() {
        places = listOf(ReaderPlace("broken", "Broken", "not a position"))
        show(null)
        tap("Read here")
        compose.onNodeWithText("Could not open this passage. Try again.")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithText("Broken").assertExists()
    }
}
