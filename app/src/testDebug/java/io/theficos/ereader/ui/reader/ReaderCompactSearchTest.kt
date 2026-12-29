package io.theficos.ereader.ui.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "w640dp-h320dp-land")
class ReaderCompactSearchTest {
    @get:Rule val compose = createComposeRule()

    @Test fun compactSearchSupportsImeCancelAndScrollingToLastResult() {
        val search = mutableStateOf(BookSearchState())
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                MaterialTheme {
                    ReaderNavigationSheet(
                        chapters = emptyList(), current = null, search = search.value,
                        onSearch = { text, _ -> search.value = BookSearchState(query = text, busy = true) },
                        onCancelSearch = {
                            if (search.value.busy) search.value = search.value.copy(busy = false, cancelled = true)
                        },
                        onJump = { false }, onDismiss = {}, edition = "abcdef123456",
                        currentReference = { null }, openReference = { false },
                    )
                }
            }
        }
        compose.onNodeWithText("Search in this book").performSemanticsAction(SemanticsActions.OnClick)
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
        list.performScrollToNode(hasSetTextAction())
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("needle")
        field.performImeAction()
        field.assertIsNotFocused()
        list.performScrollToNode(hasText("Cancel"))
        compose.onNodeWithText("Cancel").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertThat(search.value.cancelled).isTrue()
            assertThat(search.value.query).isEqualTo("needle")
            search.value = BookSearchState(query = "needle", results = List(200) { n ->
                Locator(Url("ch.xhtml")!!, MediaType.XHTML, text = Locator.Text(highlight = "needle $n"))
            })
        }
        for (index in listOf(0, 199)) {
            list.performScrollToIndex(index + 3)
            compose.onNodeWithText("needle $index").assertExists()
        }
    }

    private fun tap(label: String) = compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)

    private fun chapter(index: Int) = ReaderChapter("Chapter $index", 0, Locator(Url("c$index.xhtml")!!, MediaType.XHTML))

    private fun show(search: BookSearchState = BookSearchState(), onJump: (Locator) -> Boolean = { true }) = compose.setContent {
        MaterialTheme {
            val chapters = List(100, ::chapter)
            ReaderNavigationSheet(
                chapters = chapters, current = chapters[60].locator, search = search,
                onSearch = { _, _ -> }, onCancelSearch = {}, onJump = onJump, onDismiss = {}, edition = "abcdef123456",
                currentReference = { null }, openReference = { false },
                map = ReaderMap("no-such-file", chapters.map { it.locator }, emptyList(), emptyList(), {}, { _, _ -> emptyList() }),
            )
        }
    }

    @Test @Config(qualifiers = "w400dp-h800dp-port")
    fun `contents and map open at the current chapter with the tabs still there`() {
        show()
        compose.onNodeWithText("Chapter 60").assertIsDisplayed()
        compose.onNodeWithText("Chapter 58").assertIsDisplayed()
        tap("Book map")
        compose.onNodeWithText("Book map").assertIsSelected()
        compose.onNodeWithText("Chapter 60").assertIsDisplayed()
        compose.onNodeWithText("Contents").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w400dp-h800dp-port")
    fun `a finished search says how much it found and a jump that fails says so`() {
        val match = Locator(Url("c1.xhtml")!!, MediaType.XHTML, text = Locator.Text(before = "a ", highlight = "needle", after = " here"))
        show(BookSearchState(query = "needle", results = listOf(match, match.copy(title = "Other"))), onJump = { false })
        tap("Search in this book")
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.onNodeWithText("2 passages").assert(polite)
        tap("Other")
        compose.onNodeWithText("Could not open this passage. Try again.").assertIsDisplayed().assert(polite)
    }

    @Test fun `the words that were searched for stand out in a passage`() {
        val passage = passageText(Locator(Url("a.xhtml")!!, MediaType.XHTML,
            text = Locator.Text(before = "one ", highlight = "two", after = " three")), Color.Red)
        assertThat(passage.text).isEqualTo("one two three")
        val style = passage.spanStyles.single()
        assertThat(passage.text.substring(style.start, style.end)).isEqualTo("two")
        assertThat(style.item.fontWeight).isEqualTo(FontWeight.Bold)
    }
}
