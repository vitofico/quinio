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
@Config(sdk = [33], application = android.app.Application::class)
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

    @Test fun `Find counts the entire Unicode character at the length boundary`() {
        val expected = "a".repeat(199) + "📖"
        assertThat((expected + "b").limitBookQuery()).isEqualTo(expected)
    }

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

    @Test fun `cancellation differs from empty and continuation requires a lookahead`() = runTest {
        var count = 0
        val search = ReaderBookSearch(backgroundScope, { _, _ ->
            if (count < 0) awaitCancellation()
            List(count) { result }
        }, StandardTestDispatcher(testScheduler))
        count = -1
        search.search(publication(), "word")
        runCurrent()
        search.cancel()
        assertThat(search.state.value.cancelled).isTrue()
        for (n in listOf(0, 199, 200, 201)) {
            count = n
            search.search(publication(), "word")
            runCurrent()
            assertThat(search.state.value.cancelled).isFalse()
            assertThat(search.state.value.truncated).isEqualTo(n > 200)
        }
        search.search(publication(), "word", 200)
        runCurrent()
        assertThat(search.state.value.results).containsExactly(result)
    }

    @Test fun `speech considers all pages but only matches in the current chapter`() = runTest {
        val later = result.copy(href = Url("later.xhtml")!!)
        for (count in 1..2) {
            val pages = listOf(List(201) { result }, List(count) { later }).iterator()
            val found = collectMatches(0, "later.xhtml") { if (pages.hasNext()) pages.next() else null }
            assertThat(found).hasSize(count)
        }
    }

    @Test fun `unknown fragments do not mark an arbitrary sibling`() {
        val chapters = listOf("a", "b", "c").map {
            ReaderChapter(it, 0, result.copy(locations = Locator.Locations(fragments = listOf(it))))
        }
        assertThat(currentChapterIndex(chapters, result)).isEqualTo(-1)
        assertThat(currentChapterIndex(chapters, chapters[1].locator)).isEqualTo(1)
        assertThat(currentChapterIndex(chapters + ReaderChapter("parent", 0, result), result)).isEqualTo(3)
    }

    @Test fun `the current section is the last one the page has reached in a shared file`() {
        val chapters = listOf("a", "b", "c").map {
            ReaderChapter(it, 0, result.copy(locations = Locator.Locations(fragments = listOf(it))))
        }
        assertThat(sharedFragments(chapters, result)).containsExactly("a", "b", "c").inOrder()
        assertThat(currentChapterIndex(chapters, result, reached = "b")).isEqualTo(1)
        // A contents tap names its section itself.
        assertThat(currentChapterIndex(chapters, chapters[2].locator, reached = "b")).isEqualTo(2)
        // Nothing to ask the page when the file has one entry.
        assertThat(sharedFragments(chapters.take(1), result)).isEmpty()
    }

    @Test fun `the page lookup quotes ids from the book`() {
        assertThat(reachedFragmentScript(listOf("a\"];alert(1)//"))).contains("""["a\"];alert(1)\/\/"]""")
    }

    @Test fun `a search that reaches the end of the book returns what it found`() = runTest {
        val file = java.io.File.createTempFile("book", ".epub").apply {
            deleteOnExit()
            writeBytes(ReaderBookSearchTest::class.java.getResourceAsStream("/reader-pause.epub")!!.readBytes())
        }
        val book = io.theficos.ereader.reader.ReadiumFactory(androidx.test.core.app.ApplicationProvider.getApplicationContext())
            .open(io.theficos.ereader.reader.EpubAsset(1, file, "Book"))
        try {
            val found = findBookMatches(book, "Marker 1-01")
            assertThat(found.map { it.text.highlight }).containsExactly("Marker 1-01")
            assertThat(findBookMatches(book, "Marker 1-01", chapter = found.single().href.toString())).hasSize(1)
            assertThat(findBookMatches(book, "nowhere in this book")).isEmpty()
        } finally { book.close() }
    }
}
