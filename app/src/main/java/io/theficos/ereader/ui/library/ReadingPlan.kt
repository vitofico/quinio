package io.theficos.ereader.ui.library

import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.core.identity.contentHash
import io.theficos.ereader.core.metadata.OfflineChapter
import io.theficos.ereader.core.metadata.checkOfflineChapter
import io.theficos.ereader.core.metadata.LocalSpine
import io.theficos.ereader.data.local.db.MemoryBookmark
import java.io.File
import java.util.zip.ZipFile
import kotlinx.serialization.json.*

private val editionPattern = Regex("[a-fA-F0-9]{32}")
private fun JsonElement.string() = jsonPrimitive.also { require(it.isString) }.content
private fun JsonObject.hashes(field: String) = getValue(field).jsonArray.map { it.string().also { hash ->
    require(editionPattern.matches(hash))
}.lowercase() }.distinct()

internal data class ReadingPlan(
    val queue: List<String> = emptyList(),
    val collections: Map<String, List<String>> = emptyMap(),
    val searches: List<JsonObject> = emptyList(),
) {
    fun merge(other: ReadingPlan): ReadingPlan {
        val lists = collections.toMutableMap()
        other.collections.forEach { (name, keys) -> lists[name] = (lists[name].orEmpty() + keys).distinct() }
        return ReadingPlan((queue + other.queue).distinct(), lists, (searches + other.searches).distinct())
    }

    fun encode(includeSearches: Boolean = false) = buildJsonObject {
        put("format", "quinio-reading-lists")
        put("version", 1)
        put("queue", JsonArray(queue.map(::JsonPrimitive)))
        putJsonArray("collections") {
            collections.forEach { (name, keys) ->
                addJsonObject {
                    put("name", name)
                    put("keys", JsonArray(keys.map(::JsonPrimitive)))
                }
            }
        }
        put("searches", JsonArray(if (includeSearches) searches else emptyList()))
    }.toString()

    companion object {
        fun decode(raw: String): ReadingPlan {
            val root = Json.parseToJsonElement(raw).jsonObject
            require(root["format"] == JsonPrimitive("quinio-reading-lists") && root["version"] == JsonPrimitive(1))
            val lists = linkedMapOf<String, List<String>>()
            for (value in root.getValue("collections").jsonArray) {
                val row = value.jsonObject
                val name = row.getValue("name").string()
                require(name.isNotBlank() && name.length <= 100)
                lists[name] = (lists[name].orEmpty() + row.hashes("keys")).distinct()
            }
            val searches = root.getValue("searches").jsonArray.map { value ->
                val row = value.jsonObject
                val text = row.getValue("search").string()
                val sort = row.getValue("sort").string()
                val filter = row.getValue("filter").string()
                require(sort in setOf("Title", "Author", "Recently read", "Year", "Rating", "Progress", "Imported", "Words"))
                require(filter in setOf("All books", "Unread", "In progress", "Finished", "Downloaded", "Abandoned"))
                buildJsonObject {
                    put("search", text)
                    put("sort", sort)
                    put("filter", filter)
                    row["facets"]?.jsonObject?.let { facets ->
                        for ((key, facet) in facets) {
                            if (key == "downloaded") require(facet == JsonPrimitive(true) || facet == JsonPrimitive(false))
                            else require(key in setOf("series", "author", "subject", "language") && facet.jsonPrimitive.isString)
                        }
                        if (facets.isNotEmpty()) put("facets", facets)
                    }
                    row["reverse"]?.let {
                        require(it == JsonPrimitive(true) || it == JsonPrimitive(false))
                        if (it == JsonPrimitive(true)) put("reverse", it)
                    }
                }
            }
            return ReadingPlan(root.hashes("queue"), lists, searches.distinct())
        }
    }
}

internal fun checkBook(book: Document, locator: String?): OfflineChapter {
    val file = File(book.localPath)
    if (!file.isFile) return OfflineChapter.MISSING
    val href = if (locator.isNullOrEmpty()) null else runCatching {
        val position = Json.parseToJsonElement(locator).jsonObject
        val locations = position.getValue("locations").jsonObject
        require(position.getValue("type").string() in setOf("application/xhtml+xml", "text/html", "image/svg+xml",
            "image/jpeg", "image/png", "image/webp", "image/gif"))
        for (field in listOf("progression", "totalProgression")) {
            locations[field]?.jsonPrimitive?.let { require(!it.isString && it.double in 0.0..1.0) }
        }
        locations["position"]?.jsonPrimitive?.let { require(!it.isString && it.int > 0) }
        locations["fragments"]?.jsonArray?.forEach { require(it.string().isNotBlank()) }
        require(io.theficos.ereader.reader.ProgressTracker.parseOrNull(locator) != null)
        position.getValue("href").string()
    }.getOrNull() ?: return OfflineChapter.POSITION
    if (runCatching { contentHash(file) }.getOrNull() != book.identity.contentHash) return OfflineChapter.DAMAGED
    return checkOfflineChapter(file, href)
}

private data class PassageLocation(
    val section: Int, val progress: Double, val before: String?, val quote: String?,
)

private fun LocalSpine.locate(raw: String): PassageLocation? = runCatching {
    val locator = Json.parseToJsonElement(raw).jsonObject
    val section = index(locator.getValue("href").string()) ?: return null
    val progress = locator.getValue("locations").jsonObject.getValue("totalProgression")
        .jsonPrimitive.double.takeIf { it in 0.0..1.0 } ?: return null
    val text = locator["text"] as? JsonObject
    PassageLocation(section, progress, text?.get("before")?.string(), text?.get("highlight")?.string())
}.getOrNull()

// Ambiguous repeats and unsupported locators are safer to omit than to guess.
private fun String.uniqueStart(quote: String?): Int? {
    if (quote.isNullOrBlank()) return null
    return indexOf(quote).takeIf { it >= 0 && lastIndexOf(quote) == it }
}

internal fun verifiedRecap(book: Document, current: String, pause: MemoryBookmark?, items: List<Highlight>): List<String> {
    val edition = book.identity.contentHash ?: return emptyList()
    val file = File(book.localPath)
    return try {
        if (contentHash(file) != edition) return emptyList()
        ZipFile(file).use { zip ->
            val epub = LocalSpine(zip)
            val limit = epub.locate(current) ?: return emptyList()
            val page = epub.bodyText(limit.section) ?: return emptyList()
            val before = limit.before
            val beforeEnd = page.uniqueStart(before)?.plus(before.orEmpty().length)
            val boundary = page.uniqueStart(limit.quote) ?: beforeEnd
            fun earlier(loc: PassageLocation, quote: String): Boolean {
                if (loc.section > limit.section || loc.progress >= limit.progress) return false
                val body = if (loc.section == limit.section) page else epub.bodyText(loc.section) ?: return false
                val start = body.uniqueStart(quote) ?: return false
                return loc.section < limit.section || (boundary != null && start + quote.length <= boundary)
            }
            val saved = pause?.takeIf { it.contentHash == edition }
            val passage = saved?.passage?.takeIf { quote ->
                epub.locate(saved.locator)?.let { earlier(it, quote) } == true
            }
            val note = saved?.takeIf { it.locator == current || passage != null }?.note
            val prior = items.asSequence()
                .filter { it.deletedAt == null && it.identity.contentHash == edition && it.text.isNotBlank() }
                .mapNotNull { item -> epub.locate(item.locator)?.takeIf {
                    it.quote == item.text && it.progress < limit.progress && it.section <= limit.section
                } }
                .sortedByDescending { it.progress }.take(8)
                .firstOrNull { earlier(it, requireNotNull(it.quote)) }?.quote
            listOfNotNull(note, passage, before?.takeIf { beforeEnd != null && beforeEnd <= (boundary ?: -1) }, prior)
                .filter(String::isNotBlank).distinct()
        }
    } catch (_: Exception) { emptyList() }
}
