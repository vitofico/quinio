package io.theficos.ereader.ui.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.theficos.ereader.core.metadata.LocalSpine
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.reader.ProgressTracker
import io.theficos.ereader.reader.ReaderPlace
import io.theficos.quire.R
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Locator

internal data class MapMark(val label: String, val target: Locator, val highlightId: String? = null)
internal data class ReaderMap(
    val path: String, val order: List<Locator>, val places: List<ReaderPlace>, val highlights: List<Highlight>,
    val jumpHighlight: (String) -> Unit, val past: suspend (String, Int) -> List<Locator>,
)

private val Locator.resource get() = href.toString().substringBefore('#')
private val spaces = Regex("""\s+""")
private fun String.excerpt(size: Int) = if (length <= size) this else take(size).dropLastWhile(Char::isHighSurrogate)

internal fun mapSections(chapters: List<ReaderChapter>, order: List<Locator>): List<ReaderChapter> {
    val byResource = chapters.groupBy { it.locator.resource }
    return order.flatMap { byResource[it.resource] ?: listOf(ReaderChapter(it.title.orEmpty(), 0, it)) }
}

internal fun mapMarks(map: ReaderMap) = buildList {
    for (place in map.places) {
        val target = ProgressTracker.parseOrNull(place.locator) ?: continue
        add(MapMark(place.name, target))
    }
    for (row in map.highlights) {
        if (row.deletedAt != null) continue
        val target = ProgressTracker.parseOrNull(row.locator) ?: continue
        add(MapMark(row.text.excerpt(60), target, row.id))
    }
}.groupBy { it.target.resource }

internal fun previewSection(path: String, target: Locator): String? = ZipFile(path).use { zip ->
    val spine = LocalSpine(zip)
    val index = spine.index(target.resource) ?: return null
    val fragment = target.locations.fragments.firstOrNull()?.removePrefix("#")
        ?: target.href.toString().substringAfter('#', "").ifEmpty { null }
    spine.sectionText(index, fragment)?.replace(spaces, " ")?.trim()?.excerpt(240)?.ifEmpty { null }
}

internal fun LazyListScope.bookMapRows(
    map: ReaderMap, sections: List<ReaderChapter>, marks: Map<String, List<MapMark>>,
    selected: Int?, select: (Int) -> Unit, jump: (Locator) -> Unit,
) {
    item { Text(stringResource(R.string.reader_map_hint)) }
    sections.forEachIndexed { index, section ->
        item {
            val title = section.title.ifBlank { stringResource(R.string.reader_section_number, index + 1) }
            val grouped = marks[section.locator.resource].orEmpty()
            val bookmarks = grouped.count { it.highlightId == null }
            val saved = stringResource(R.string.reader_places)
            val highlighted = stringResource(R.string.reader_map_passages)
            val open = selected == index
            val state = stringResource(if (open) R.string.notebook_expanded else R.string.notebook_collapsed)
            TextButton(
                onClick = { select(index) },
                modifier = Modifier.fillMaxWidth().padding(start = (section.depth * 12).dp).semantics {
                    stateDescription = state
                    if (open) collapse { select(index); true } else expand { select(index); true }
                },
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Text(title)
                    if (grouped.isNotEmpty()) Text(
                        stringResource(R.string.reader_map_chapter_marks, saved, bookmarks, highlighted, grouped.size - bookmarks),
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            if (open) {
                var excerpt by remember(section, map.path) { mutableStateOf<String?>(null) }
                LaunchedEffect(section, map.path) {
                    excerpt = try {
                        withContext(Dispatchers.IO) { previewSection(map.path, section.locator).orEmpty() }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { "" }
                }
                Text(when (val text = excerpt) {
                    null -> stringResource(R.string.common_loading)
                    "" -> stringResource(R.string.reader_map_unavailable)
                    else -> text
                })
                val action = stringResource(R.string.reader_map_jump)
                TextButton(onClick = { jump(section.locator) }) { Text("$action · $title") }
            }
        }
        if (selected == index) {
            // Individual marks are lazy, even for heavily annotated chapters.
            itemsIndexed(marks[section.locator.resource].orEmpty()) { _, mark ->
                val kind = stringResource(if (mark.highlightId != null) R.string.reader_map_passages else R.string.reader_places)
                TextButton(onClick = {
                    if (mark.highlightId != null) map.jumpHighlight(mark.highlightId) else jump(mark.target)
                }) { Text("${stringResource(R.string.reader_map_jump)} · $kind · ${mark.label}") }
            }
        }
    }
}

internal fun priorText(body: String, anchor: String?): String? {
    if (anchor.isNullOrBlank()) return null
    val end = body.indexOf(anchor)
    return if (end < 0 || body.lastIndexOf(anchor) != end) null else body.substring(0, end)
}

/** The query and its context run only over prior text. No future match count or title
 * is sent to the UI, even if a chapter contains the same query on both sides. */
internal suspend fun readPastMentions(
    path: String, order: List<Locator>, current: Locator, verifiedAnchor: String?, query: String, offset: Int,
): List<Locator> {
    if (query.isBlank()) return emptyList()
    val chapter = order.indices.singleOrNull { order[it].resource == current.resource } ?: return emptyList()
    val results = mutableListOf<Locator>()
    var skip = offset
    ZipFile(path).use { zip ->
        val spine = LocalSpine(zip)
        val boundary = spine.index(current.resource) ?: return emptyList()
        for (index in 0..chapter) {
            currentCoroutineContext().ensureActive()
            val section = order[index]
            val local = spine.index(section.resource) ?: continue
            if (index < chapter && local >= boundary || index == chapter && verifiedAnchor.isNullOrBlank()) continue
            val body = try {
                spine.sectionText(local, anchor = if (index == chapter) verifiedAnchor else null)
            } catch (_: Exception) { null } ?: continue
            val prior = if (index == chapter) priorText(body, verifiedAnchor) ?: continue else body
            val text = prior.replace(spaces, " ")
            var from = 0
            while (from < text.length) {
                currentCoroutineContext().ensureActive()
                val at = text.indexOf(query, from, ignoreCase = true)
                if (at < 0) break
                from = at + query.length
                if (skip > 0) { skip--; continue }
                results.add(section.copy(title = null, text = Locator.Text(
                    before = text.substring((at - 48).coerceAtLeast(0), at).dropWhile(Char::isLowSurrogate),
                    highlight = text.substring(at, from),
                    after = text.substring(from, minOf(text.length, from + 48)).dropLastWhile(Char::isHighSurrogate),
                )))
                if (results.size > ReaderBookSearch.MAX_RESULTS) return results
            }
        }
    }
    return results
}
