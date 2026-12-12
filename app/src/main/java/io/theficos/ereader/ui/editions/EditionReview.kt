package io.theficos.ereader.ui.editions

import io.theficos.ereader.core.identity.contentHash
import io.theficos.ereader.core.metadata.LocalSpine
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.reader.HighlightLocation
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import org.w3c.dom.Element
import org.w3c.dom.Node

internal data class Excerpt(val before: String, val after: String, val href: String)
internal data class EditionMatch(
    val mark: Highlight, val original: Excerpt?, val destination: Excerpt? = null,
    val locator: String? = null, val multiple: Boolean = false,
)

internal fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }

private data class Span(val path: List<Int>, val type: Int, val start: Int, val end: Int) {
    fun point(position: Int) = buildJsonObject {
        put("path", JsonArray(path.map(::JsonPrimitive)))
        put("nodeType", type)
        put("offset", position - start)
    }
}

/** Reproduce the version 3 content tree in quire-structural-anchors.js. DOM offsets are UTF-16. */
private class Chapter(body: Element, val href: String) {
    private val spans = mutableListOf<Span>()
    private val content = StringBuilder()
    private fun tree(node: Node, path: List<Int>): JsonArray {
        require(path.size <= 128)
        val type = node.nodeType.toInt()
        if (type == 3 || type == 4) {
            val text = node.nodeValue
            val start = content.length
            content.append(text)
            spans += Span(path, type, start, content.length)
            return buildJsonArray { add(type); add(text) }
        }
        val nodes = node.childNodes
        var childIndex = 0
        val children = buildJsonArray {
            for (i in 0 until nodes.length) {
                val child = nodes.item(i)
                if (child is Element) {
                    val id = child.getAttribute("id")
                    if (child.localName.lowercase() in setOf("script", "style", "noscript") ||
                        id == "readium-virtual-page" || (child.hasAttribute("data-group") && id.startsWith("r2-decoration-"))) continue
                } else if (child.nodeType.toInt() !in 3..4) continue
                add(tree(child, path + childIndex++))
            }
        }
        return buildJsonArray { add(1); add(JsonPrimitive(node.namespaceURI)); add(node.localName); add(children) }
    }
    private val root = tree(body, emptyList())
    val hash by lazy { digest(root.toString()) }
    val text = content.toString()

    fun excerpt(start: Int, length: Int): Excerpt {
        val end = start + length
        val left = (start - 48).coerceAtLeast(0)
        val right = (end + 48).coerceAtMost(text.length)
        return Excerpt(
            text.substring(if (left < start && text[left].isLowSurrogate()) left + 1 else left, start),
            text.substring(end, if (right > end && text[right - 1].isHighSurrogate()) right - 1 else right), href,
        )
    }

    fun locator(start: Int, quote: String, chapter: Int, count: Int): String {
        val end = start + quote.length
        val context = excerpt(start, quote.length)
        val anchor = buildJsonObject {
            put("version", 3)
            put("documentHash", hash)
            put("href", href)
            put("quote", quote)
            put("rangeText", quote)
            put("start", spans.first { start in it.start until it.end }.point(start))
            put("end", spans.first { end - 1 in it.start until it.end }.point(end))
        }
        val fraction = start.toDouble() / text.length
        return buildJsonObject {
            put("href", href)
            put("type", "application/xhtml+xml")
            putJsonObject("locations") {
                put("progression", fraction)
                put("totalProgression", (chapter + fraction) / count)
                put("quireDomRange", anchor.toString())
            }
            putJsonObject("text") {
                put("highlight", quote)
                put("before", context.before)
                put("after", context.after)
            }
        }.toString()
    }
}

private fun Document.verifiedFile() = File(localPath).also { require(contentHash(it) == identity.contentHash) }

private fun Excerpt.agreesWith(other: Excerpt): Boolean {
    val left = before.trimEnd().takeLast(16)
    val right = after.trimStart().take(16)
    return (left.isNotBlank() && other.before.trimEnd().endsWith(left)) ||
        (right.isNotBlank() && other.after.trimStart().startsWith(right))
}

/** Read-only, one XHTML chapter in memory at a time. Ambiguous source or target text is never copied. */
internal suspend fun compareEditions(source: Document, target: Document, marks: List<Highlight>): List<EditionMatch> {
    require(source.identity.contentHash != target.identity.contentHash)
    val rows = marks.filter { it.deletedAt == null && it.identity.contentHash == source.identity.contentHash && it.text.isNotBlank() }
        .map { EditionMatch(it, null) }.toMutableList()
    ZipFile(source.verifiedFile()).use { file ->
        val spine = LocalSpine(file)
        rows.indices.groupBy { index ->
            HighlightLocation.parse(rows[index].mark.locator)?.locator?.href?.toString()?.let(spine::index)
        }.forEach { (chapterIndex, indexes) ->
            currentCoroutineContext().ensureActive()
            if (chapterIndex == null) return@forEach
            val body = spine.body(chapterIndex) ?: return@forEach
            val chapter = Chapter(body, spine.chapterHref(chapterIndex))
            for (index in indexes) {
                val row = rows[index]
                val quote = row.mark.text
                val at = chapter.text.indexOf(quote)
                if (at < 0 || chapter.text.lastIndexOf(quote) != at) continue
                val raw = Json.parseToJsonElement(row.mark.locator).jsonObject["locations"]?.jsonObject?.get("quireDomRange") ?: continue
                val anchor = if (raw is JsonPrimitive) Json.parseToJsonElement(raw.content) else raw
                if (anchor.jsonObject["documentHash"] != JsonPrimitive(chapter.hash) ||
                    anchor.jsonObject["quote"] != JsonPrimitive(quote) || anchor.jsonObject["rangeText"] != JsonPrimitive(quote)) continue
                rows[index] = row.copy(original = chapter.excerpt(at, quote.length))
            }
        }
    }
    ZipFile(target.verifiedFile()).use { file ->
        val spine = LocalSpine(file)
        for (i in 0 until spine.size) {
            currentCoroutineContext().ensureActive()
            val chapter = Chapter(spine.body(i) ?: continue, spine.chapterHref(i))
            for (index in rows.indices) {
                val row = rows[index]
                val sourceContext = row.original ?: continue
                if (row.multiple) continue
                val quote = row.mark.text
                var at = chapter.text.indexOf(quote)
                while (at >= 0) {
                    val destination = chapter.excerpt(at, quote.length)
                    if (sourceContext.agreesWith(destination)) {
                        if (rows[index].destination != null) {
                            rows[index] = row.copy(destination = null, locator = null, multiple = true)
                            break
                        }
                        val locator = chapter.locator(at, quote, i, spine.size)
                        if (HighlightLocation.parse(locator) != null) rows[index] = row.copy(destination = destination, locator = locator)
                    }
                    at = chapter.text.indexOf(quote, at + 1)
                }
            }
        }
    }
    return rows
}
