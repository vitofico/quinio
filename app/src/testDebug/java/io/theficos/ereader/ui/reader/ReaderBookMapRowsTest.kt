package io.theficos.ereader.ui.reader

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ReaderBookMapRowsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `a section says whether it is open and can be opened and closed by name`() {
        var selected by mutableStateOf<Int?>(null)
        val section = ReaderChapter("First", 0, Locator(Url("one.xhtml")!!, MediaType.XHTML))
        val map = ReaderMap("no-such-file", emptyList(), emptyList(), emptyList(), {}, { _, _ -> emptyList() })
        compose.setContent {
            MaterialTheme {
                LazyColumn { bookMapRows(map, listOf(section), emptyMap(), selected, { selected = if (selected == it) null else it }, {}) }
            }
        }
        fun says(state: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)
        compose.onNodeWithText("First").assert(says("Collapsed")).performSemanticsAction(SemanticsActions.Expand)
        compose.onNodeWithText("First").assert(says("Expanded")).performSemanticsAction(SemanticsActions.Collapse)
        compose.onNodeWithText("First").assert(says("Collapsed"))
    }
}
