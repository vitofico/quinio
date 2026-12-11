package io.theficos.ereader.ui.reader

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.shared.util.resource.Resource
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReaderBookSearchTest {
    private val one = Link(Url("one.xhtml")!!, MediaType.XHTML, title = "One")
    private val two = Link(Url("two.xhtml")!!, MediaType.XHTML, title = "Two")
    private fun publication(toc: List<Link> = emptyList()) = Publication(
        Manifest(metadata = Metadata(), readingOrder = listOf(one, two), tableOfContents = toc),
        object : Container<Resource> {
            override val entries = emptySet<Url>()
            override fun get(url: Url): Resource? = null
            override fun close() {}
        },
    )
    private val result = Locator(Url("two.xhtml")!!, MediaType.XHTML, text = Locator.Text(highlight = "match"))

    @Test fun `contents retain nesting and absent contents fall back to reading order`() {
        assertThat(readerChapters(publication()).map { it.title }).containsExactly("One", "Two").inOrder()
        val chapters = readerChapters(publication(listOf(one.copy(children = listOf(two)))))
        assertThat(chapters.map { it.depth }).containsExactly(0, 1).inOrder()
    }

    @Test fun `a newer search cancels the previous query and failure clears stale results`() = runTest {
        var cancelled = false
        val search = ReaderBookSearch(backgroundScope, searcher = { _, query ->
            when (query) {
                "slow" -> try { awaitCancellation() } finally { cancelled = true }
                "fail" -> error("failed")
                else -> listOf(result)
            }
        }, dispatcher = StandardTestDispatcher(testScheduler))
        search.search(publication(), "slow"); runCurrent()
        assertThat(search.state.value.busy).isTrue()
        search.search(publication(), " next "); runCurrent()
        assertThat(cancelled).isTrue()
        assertThat(search.state.value.query).isEqualTo("next")
        assertThat(search.state.value.results).containsExactly(result)
        search.search(publication(), "fail"); runCurrent()
        assertThat(search.state.value.failed).isTrue()
        assertThat(search.state.value.results).isEmpty()
    }

    @Test fun `result and query limits are explicit and cancellation stops the busy state`() = runTest {
        val search = ReaderBookSearch(backgroundScope, searcher = { _, _ -> List(300) { result } }, dispatcher = StandardTestDispatcher(testScheduler))
        search.search(publication(), "q".repeat(300)); runCurrent()
        assertThat(search.state.value.query).hasLength(200)
        assertThat(search.state.value.results).hasSize(200)
        assertThat(search.state.value.truncated).isTrue()
        search.cancel()
        assertThat(search.state.value.busy).isFalse()
        search.search(publication(), " ")
        assertThat(search.state.value).isEqualTo(BookSearchState())
    }
}
