package io.theficos.ereader.ui.reader

import io.theficos.ereader.core.model.Highlight
import java.net.URLEncoder
import kotlinx.serialization.json.*

internal enum class NotebookFormat(val extension: String, val mime: String) {
    JSON("json", "application/json"), MARKDOWN("md", "text/markdown"), ANNOTATION("jsonld", "application/ld+json")
}

internal fun exportNotebook(rows: List<Highlight>, format: NotebookFormat, comments: Boolean, locations: Boolean): String {
    val items = rows.filter { it.deletedAt == null }.sortedWith(
        compareBy<Highlight> { it.identity.contentHash }.thenBy { it.createdAt }.thenBy { it.id },
    )
    return when (format) {
        NotebookFormat.JSON -> buildJsonObject {
            put("format", "quinio-notebook")
            put("version", 1)
            putJsonArray("passages") {
                items.forEach { row ->
                    addJsonObject {
                        put("id", row.id)
                        put("title", row.bookTitle)
                        put("author", row.bookAuthor.orEmpty())
                        put("edition", row.identity.contentHash)
                        put("text", row.text)
                        put("created_at", row.createdAt)
                        put("colour", row.colour.name)
                        if (comments) put("comment", row.comment)
                        if (locations) put("locator", row.locator)
                    }
                }
            }
        }.toString()
        NotebookFormat.MARKDOWN -> "# Quinio\n\n" + items.joinToString("\n---\n\n") { item ->
            val byline = listOfNotNull(item.bookTitle, item.bookAuthor?.takeIf { it.isNotEmpty() })
                .joinToString(" — ").replace(Regex("[\\r\\n]"), " ")
            buildString {
                append("## $byline\n\n")
                append(item.text.split('\n').joinToString("\n") { "> $it" })
                append("\n\n")
                if (comments && !item.comment.isNullOrEmpty()) append("${item.comment}\n\n")
                append("Edition: ${item.identity.contentHash}\n")
                if (locations && item.locator.isNotEmpty()) append("\nLocator: ${JsonPrimitive(item.locator)}\n")
            }
        }
        NotebookFormat.ANNOTATION -> buildJsonArray {
            items.forEach { row -> add(annotation(row, comments, locations)) }
        }.toString()
    }
}

private fun annotation(row: Highlight, comments: Boolean, locations: Boolean) = buildJsonObject {
    val locator = if (locations) runCatching { Json.parseToJsonElement(row.locator).jsonObject }.getOrNull() else null
    fun JsonObject?.string(key: String) = (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    val href = locator.string("href")?.let {
        "#" + URLEncoder.encode(it, "UTF-8").replace("+", "%20").replace("%7E", "~")
            .replace("%21", "!").replace("%27", "'").replace("%28", "(").replace("%29", ")")
    }.orEmpty()
    val context = locator?.get("text") as? JsonObject
    put("@context", "http://www.w3.org/ns/anno.jsonld")
    put("type", "Annotation")
    put("id", "urn:uuid:${row.id}")
    put("motivation", "highlighting")
    putJsonObject("target") {
        put("source", "urn:quinio:edition:${row.identity.contentHash}$href")
        putJsonObject("selector") {
            put("type", "TextQuoteSelector")
            put("exact", row.text)
            context.string("before")?.let { text ->
                val length = minOf(64, text.codePointCount(0, text.length))
                put("prefix", text.substring(text.offsetByCodePoints(text.length, -length)))
            }
            context.string("after")?.let { text ->
                val length = minOf(64, text.codePointCount(0, text.length))
                put("suffix", text.substring(0, text.offsetByCodePoints(0, length)))
            }
        }
    }
    if (comments && !row.comment.isNullOrEmpty()) putJsonObject("body") {
        put("type", "TextualBody")
        put("value", row.comment)
        put("purpose", "commenting")
    }
}

internal fun duePassages(items: List<Highlight>, now: Long, due: (String) -> Long): List<String> =
    items.asSequence().filter { it.deletedAt == null && it.text.isNotBlank() && due(it.id) <= now }
        .map { it.id }.distinct().take(5).toList()
