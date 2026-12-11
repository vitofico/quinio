package io.theficos.ereader.ui.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.search.search

internal data class ReaderChapter(val title: String, val depth: Int, val locator: Locator)
internal fun readerChapters(publication: Publication): List<ReaderChapter> = buildList {
    fun visit(links: List<Link>, depth: Int) {
        links.forEach { link ->
            publication.locatorFromLink(link)?.let { add(ReaderChapter(link.title.orEmpty(), depth, it)) }
            visit(link.children, (depth + 1).coerceAtMost(8))
        }
    }
    visit(publication.tableOfContents.ifEmpty { publication.readingOrder }, 0)
}

internal fun currentChapterIndex(chapters: List<ReaderChapter>, current: Locator?): Int {
    current ?: return -1
    val resource = current.href.toString().substringBefore('#')
    val candidates = chapters.indices.filter { chapters[it].locator.href.toString().substringBefore('#') == resource }
    return candidates.lastOrNull { index ->
        val fragments = chapters[index].locator.locations.fragments
        fragments.isNotEmpty() && fragments.any { it in current.locations.fragments }
    } ?: candidates.firstOrNull() ?: -1
}

internal data class BookSearchState(
    val query: String = "", val results: List<Locator> = emptyList(),
    val busy: Boolean = false, val failed: Boolean = false, val truncated: Boolean = false,
)

/** Readium extracts searchable text and occurrence locators; no extra copy of the book is stored. */
internal class ReaderBookSearch(
    private val scope: CoroutineScope,
    private val searcher: suspend (Publication, String) -> List<Locator> = ::findBookMatches,
    private val dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
) {
    private val _state = MutableStateFlow(BookSearchState())
    val state = _state.asStateFlow()
    private var work: Job? = null
    private var generation = 0

    fun cancel() { generation++; work?.cancel(); _state.value = _state.value.copy(busy = false) }

    fun search(publication: Publication, query: String) {
        cancel()
        val text = query.trim().take(200)
        if (text.isEmpty()) { _state.value = BookSearchState(); return }
        val token = generation
        _state.value = BookSearchState(query = text, busy = true)
        work = scope.launch {
            try {
                val results = withContext(dispatcher) { searcher(publication, text) }
                if (token == generation) _state.value = BookSearchState(text, results.take(MAX_RESULTS), truncated = results.size >= MAX_RESULTS)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (token == generation) _state.value = BookSearchState(query = text, failed = true) }
        }
    }

    companion object { const val MAX_RESULTS = 200 }
}

internal suspend fun findBookMatches(publication: Publication, query: String): List<Locator> {
    val iterator = publication.search(query) ?: error("Search unavailable")
    try {
        val found = mutableListOf<Locator>()
        while (found.size < ReaderBookSearch.MAX_RESULTS) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val page = iterator.next() ?: break
            val batch = page.getOrNull() ?: error("Search failed")
            found += batch.locators
        }
        return found
    } finally { iterator.close() }
}
