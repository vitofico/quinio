package io.theficos.ereader.ui.catalog

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.opds.OpdsFacet
import io.theficos.ereader.data.opds.OpdsFeed
import io.theficos.ereader.data.opds.OpdsPublication
import io.theficos.ereader.data.opds.OpdsSearchLink
import io.theficos.ereader.queue.QueueState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class CatalogPageComposeTest {
    @get:Rule val compose = createComposeRule()

    private var page by mutableStateOf(page("empty", 0))

    private fun page(name: String, books: Int, query: String = "", facets: List<OpdsFacet> = emptyList()) =
        CatalogUiState.Loaded(
            url = "https://books.example/$name",
            feed = OpdsFeed(
                title = name, navigation = emptyList(),
                publications = List(books) {
                    OpdsPublication("$name ${it + 1}", null, "https://books.example/$name/$it.epub", null)
                },
                searchLink = OpdsSearchLink("/search?q={searchTerms}", "https://books.example/", isDescription = false),
                facets = facets, nextHref = "https://books.example/$name/next".takeIf { books > 0 },
            ),
            query = query, visit = name.hashCode(),
        )

    private fun show(first: CatalogUiState.Loaded) {
        page = first
        compose.setContent {
            RememberedPage(rememberSaveableStateHolder(), page) {
                CatalogPage(
                    state = page, downloadedHashes = emptyMap(), queue = QueueState(), catalogKey = null, coverScope = null,
                    onPlan = {}, storedCovers = emptyMap(), sort = CatalogSort.AS_SHOWN, languageFilter = null, onSort = {},
                    onNavigate = {}, onBack = {}, onSearch = {}, onDownload = {}, onShowDetails = {},
                )
            }
        }
    }

    private val grid get() = compose.onNode(hasScrollToIndexAction())

    @Test fun `back returns to where the reader was, and a new page starts at its top`() {
        val list = page("list", 40)
        show(list)
        grid.performScrollToIndex(30)
        val seen = compose.onNodeWithText("list 28", substring = true).getUnclippedBoundsInRoot()

        page = page("section", 40)
        compose.onNodeWithText("section", substring = false).assertExists()
        compose.onNodeWithText("list 28", substring = true).assertDoesNotExist()
        page = list

        assertThat(compose.onNodeWithText("list 28", substring = true).getUnclippedBoundsInRoot()).isEqualTo(seen)
    }

    @Test fun `the end of a page clears the scan button`() {
        show(page("list", 40))
        // The title, the search field, the books' heading, the books, then the paging row.
        grid.performScrollToIndex(43)
        val bottom = compose.onRoot().getUnclippedBoundsInRoot().bottom
        assertThat(compose.onNodeWithText("Next page").getUnclippedBoundsInRoot().bottom).isLessThan(bottom - 72.dp)
    }

    @Test fun `a phone fits two books in a row`() = assertThat(booksInFirstRow()).isEqualTo(2)

    @Test @Config(qualifiers = "w1000dp-h800dp")
    fun `a wide window fits more books in a row`() = assertThat(booksInFirstRow()).isEqualTo(6)

    private fun booksInFirstRow(): Int {
        show(page("list", 8))
        val tops = (1..8).mapNotNull {
            compose.onAllNodesWithText("list $it").fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
        }
        return tops.count { it == tops.min() }
    }

    @Test fun `an empty page says so and names the words searched for`() {
        show(page("nothing", 0))
        compose.onNodeWithText("Nothing found.").assertExists()
        page = page("results", 0, query = "zzz")
        compose.onNodeWithText("Nothing found for “zzz”.").assertExists()
        compose.onNodeWithText("zzz").assertExists()
        page = page("filtered", 0, facets = listOf(OpdsFacet("Italian", "https://books.example/it", "Language", true)))
        compose.onNodeWithText("No books match these filters.").assertExists()
    }

    @Test fun `a page counts the entries it cannot offer`() {
        fun without(name: String, books: Int, count: Int) = page(name, books).let { it.copy(feed = it.feed.copy(withoutEpub = count)) }
        show(without("comics", 0, 12))
        compose.onNodeWithText("12 items here have no EPUB.").assertExists()
        compose.onNodeWithText("Nothing found.").assertDoesNotExist()
        page = without("mixed", 1, 1)
        // The title, the search field, the books' heading and the book come first.
        grid.performScrollToIndex(4)
        compose.onNodeWithText("1 item here has no EPUB.").assertExists()
    }
}
