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
import org.json.JSONArray
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.util.getOrElse

/** Bound the Find field without breaking a supplementary-plane character at the edge. */
internal fun String.limitBookQuery(): String =
    if (length <= 200 || codePointCount(0, length) <= 200) this else substring(0, offsetByCodePoints(0, 200))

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

private fun fragments(locator: Locator): List<String> = locator.locations.fragments +
    listOfNotNull(locator.href.toString().substringAfter('#', "").takeIf { it.isNotBlank() })

private fun entriesInFile(chapters: List<ReaderChapter>, current: Locator): List<Int> {
    val resource = current.href.toString().substringBefore('#')
    return chapters.indices.filter { chapters[it].locator.href.toString().substringBefore('#') == resource }
}

/** The ids to look up on the page when several contents entries share its file; see [reachedFragmentScript]. */
internal fun sharedFragments(chapters: List<ReaderChapter>, current: Locator?): List<String> {
    val entries = entriesInFile(chapters, current ?: return emptyList())
    return if (entries.size < 2) emptyList() else entries.flatMap { fragments(chapters[it].locator) }.distinct()
}

/** [reached] is the last of [sharedFragments] that begins on or before the page, null while that is unknown. */
internal fun currentChapterIndex(chapters: List<ReaderChapter>, current: Locator?, reached: String? = null): Int {
    current ?: return -1
    val candidates = entriesInFile(chapters, current)
    val known = fragments(current)
    return candidates.firstOrNull { index -> fragments(chapters[index].locator).any { it in known } }
        ?: candidates.lastOrNull { reached != null && reached in fragments(chapters[it].locator) }
        ?: candidates.singleOrNull { fragments(chapters[it].locator).isEmpty() } ?: -1
}

/**
 * The position a page turn reports carries no fragment, so the page itself has to say which of
 * [ids] it has reached. One that begins on the page counts: a tap in the contents lands there.
 */
internal fun reachedFragmentScript(ids: List<String>): String = """
    (function () {
      var ids = ${JSONArray(ids)};
      var page = document.scrollingElement || document.documentElement;
      var scrolled = page.scrollHeight > page.clientHeight;
      var rtl = getComputedStyle(document.documentElement).direction === 'rtl';
      var reached = null;
      for (var i = 0; i < ids.length; i++) {
        var node = document.getElementById(ids[i]);
        if (!node || !node.getClientRects().length) continue;
        var r = node.getBoundingClientRect();
        if (scrolled ? r.top < window.innerHeight : rtl ? r.right > 0 : r.left < window.innerWidth) reached = ids[i];
      }
      return reached;
    })()
""".trimIndent()

internal data class BookSearchState(
    val query: String = "", val results: List<Locator> = emptyList(),
    val busy: Boolean = false, val failed: Boolean = false, val truncated: Boolean = false,
    val offset: Int = 0, val cancelled: Boolean = false,
)

internal class ReaderBookSearch(
    private val scope: CoroutineScope,
    private val searcher: (suspend (Publication, String) -> List<Locator>)? = null,
    private val dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
) {
    private val _state = MutableStateFlow(BookSearchState())
    val state = _state.asStateFlow()
    private var work: Job? = null
    private var generation = 0

    fun cancel() {
        generation++
        work?.cancel()
        if (_state.value.busy) _state.value = _state.value.copy(busy = false, cancelled = true)
    }

    fun search(publication: Publication, query: String, offset: Int = 0) {
        start(query, offset) { text, start ->
            searcher?.invoke(publication, text)?.drop(start)?.take(MAX_RESULTS + 1)
                ?: findBookMatches(publication, text, start)
        }
    }

    fun start(query: String, offset: Int, lookup: suspend (String, Int) -> List<Locator>) {
        cancel()
        val text = query.trim().limitBookQuery()
        if (text.isEmpty()) { _state.value = BookSearchState(); return }
        val token = generation
        _state.value = BookSearchState(query = text, busy = true, offset = offset)
        work = scope.launch {
            try {
                val results = withContext(dispatcher) { lookup(text, offset) }
                if (token == generation) _state.value = BookSearchState(
                    text, results.take(MAX_RESULTS), truncated = results.size > MAX_RESULTS, offset = offset,
                )
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (token == generation) _state.value = BookSearchState(query = text, failed = true) }
        }
    }

    companion object { const val MAX_RESULTS = 200 }
}

/** Reopen on explicit paging so no iterator outlives the search or keeps the publication open. */
internal suspend fun findBookMatches(
    publication: Publication, query: String, offset: Int = 0, chapter: String? = null,
): List<Locator> {
    val iterator = publication.search(query) ?: error("Search unavailable")
    try {
        return collectMatches(offset, chapter) {
            // The end of the book is a page without anything in it, not a failure.
            iterator.next().getOrElse { error("Search failed") }?.locators
        }
    } finally { iterator.close() }
}

internal suspend fun collectMatches(
    offset: Int, chapter: String?, next: suspend () -> List<Locator>?,
): List<Locator> {
    val limit = if (chapter == null) ReaderBookSearch.MAX_RESULTS + 1 else 2
    val found = mutableListOf<Locator>()
    var skip = offset
    while (true) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val batch = next() ?: return found
        for (locator in batch) {
            if (chapter != null && locator.href.toString().substringBefore('#') != chapter) continue
            if (skip > 0) { skip--; continue }
            found += locator
            if (found.size == limit) return found
        }
    }
}
