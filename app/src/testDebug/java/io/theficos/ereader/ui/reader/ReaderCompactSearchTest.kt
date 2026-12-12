package io.theficos.ereader.ui.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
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
                        onJump = {}, onDismiss = {}, edition = "abcdef123456",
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
}
