package io.theficos.ereader.data.opds

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

const val OPDS_ACCEPT = "application/opds+json, application/opds-publication+json, application/atom+xml, application/xml, text/xml"

/** Recognize JSON without decoding an Atom document or allocating a second copy of its text. */
internal fun looksLikeJsonObject(bytes: ByteArray): Boolean {
    var offset = if (bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()) 3 else 0
    while (offset < bytes.size && (bytes[offset] == 0x20.toByte() || bytes[offset] == 0x09.toByte() || bytes[offset] == 0x0a.toByte() || bytes[offset] == 0x0d.toByte())) offset++
    return offset < bytes.size && bytes[offset] == '{'.code.toByte()
}

/** Shared by setup probes and the client; Atom input is rejected before any JSON decoding. */
fun parseOpdsJsonOrNull(bytes: ByteArray, baseUrl: String): OpdsFeed? {
    if (!looksLikeJsonObject(bytes)) return null
    return runCatching { parseOpds2(bytes, baseUrl.toHttpUrl()) }.getOrNull()
}

/** OPDS 2 JSON, restricted to the same plain EPUB acquisition contract as OPDS 1. */
internal fun parseOpds2(bytes: ByteArray, base: HttpUrl, locale: java.util.Locale = java.util.Locale.getDefault()): OpdsFeed {
    val offset = if (bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte()) 3 else 0
    val root = Json.parseToJsonElement(bytes.decodeToString(startIndex = offset)) as? JsonObject
        ?: throw IllegalArgumentException("Expected an OPDS JSON object")
    require(root["metadata"] is JsonObject && listOf("publications", "navigation", "groups", "links").any { root[it] is JsonArray }) {
        "Expected an OPDS JSON feed or publication"
    }
    fun target(link: JsonObject?): String? {
        val raw = link?.get("href").plainText()?.takeIf { it.isNotBlank() } ?: return null
        val url = base.resolve(raw) ?: return null
        return url.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.toString()
    }
    fun navigation(links: List<JsonObject>) = links.mapNotNull { link ->
        target(link)?.let { OpdsNavigationLink(link["title"].localizedText(locale).ifBlank { it }, it) }
    }
    val links = root["links"].objects()
    val groups = root["groups"].objects()
    val navigationLinks = root["navigation"].objects() + groups.flatMap { it["navigation"].objects() }
    val entries = buildList<Pair<JsonObject, String?>> {
        root["publications"].objects().forEach { add(it to null) }
        groups.forEach { group ->
            val name = (group["metadata"] as? JsonObject)?.get("title").localizedText(locale).ifBlank { null }
            group["publications"].objects().forEach { add(it to name) }
        }
        if (root["publications"] !is JsonArray && groups.isEmpty() &&
            links.any { link -> link.relations().any { it.startsWith("http://opds-spec.org/acquisition") } }
        ) add(root to null)
    }
    val publications = entries.mapNotNull { (publication, group) ->
        val metadata = publication["metadata"] as? JsonObject ?: return@mapNotNull null
        val entryLinks = publication["links"].objects()
        val acquisition = entryLinks.firstOrNull { link ->
            isEpubMediaType(link["type"].plainText().orEmpty().substringBefore(';').trim()) &&
                link.relations().any(::isAcquisitionRel)
        }
        val download = target(acquisition) ?: return@mapNotNull null
        val authors = when (val value = metadata["author"]) {
            is JsonArray -> value
            else -> listOfNotNull(value)
        }.mapNotNull { contributor ->
            val name = if (contributor is JsonObject) contributor["name"] else contributor
            name.localizedText(locale).trim().ifEmpty { null }
        }
        val images = publication["images"].objects()
        val image = images.firstOrNull { it["type"].plainText()?.startsWith("image/") == true } ?: images.firstOrNull()
        val identifier = metadata["identifier"].plainText()?.trim()?.takeIf { it.isNotEmpty() }
        OpdsPublication(
            title = cleanEntryTitle(metadata["title"].localizedText(locale).ifBlank { "Untitled" }),
            author = authors.firstOrNull(),
            authors = authors,
            language = when (val value = metadata["language"]) {
                is JsonArray -> value.firstNotNullOfOrNull { it.plainText()?.trim()?.ifEmpty { null } }
                else -> value.plainText()?.trim()?.ifEmpty { null }
            },
            group = group,
            epubDownloadHref = download,
            coverUrl = target(image),
            description = metadata["description"].localizedText(locale).replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() },
            webUrl = target(entryLinks.firstOrNull { "alternate" in it.relations() && it["type"].plainText() == "text/html" }),
            opdsDcId = identifier,
            entryId = identifier,
        )
    }.distinctBy { it.epubDownloadHref }
    val search = links.firstOrNull { "search" in it.relations() }
    val searchHref = search?.get("href").plainText()?.takeIf { it.isNotBlank() }
    val descriptionSearch = search?.get("type").plainText()?.substringBefore(';') == "application/opensearchdescription+xml"
    return OpdsFeed(
        title = (root["metadata"] as JsonObject)["title"].localizedText(locale),
        navigation = navigation(navigationLinks),
        publications = publications,
        searchLink = searchHref?.let {
            if (descriptionSearch) target(search)?.let { address -> OpdsSearchLink(address, address, true) }
            else OpdsSearchLink(it, base.toString(), false)
        },
        latestHref = target((links + navigationLinks).firstOrNull { "http://opds-spec.org/sort/new" in it.relations() }),
        nextHref = target(links.firstOrNull { "next" in it.relations() }),
        previousHref = target(links.firstOrNull { link -> link.relations().any { it == "previous" || it == "prev" } }),
        facets = root["facets"].objects().flatMap { facet ->
            val group = (facet["metadata"] as? JsonObject)?.get("title").localizedText(locale).takeIf { it.isNotBlank() }
            facet["links"].objects().mapNotNull { link ->
                val href = target(link) ?: return@mapNotNull null
                val title = link["title"].localizedText(locale).takeIf { it.isNotBlank() } ?: return@mapNotNull null
                OpdsFacet(title, href, group, ((link["properties"] as? JsonObject)?.get("activeFacet") as? JsonPrimitive)?.booleanOrNull == true)
            }
        },
    )
}

private fun JsonElement?.plainText(): String? = (this as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.localizedText(locale: java.util.Locale): String = when (this) {
    is JsonPrimitive -> contentOrNull.orEmpty()
    is JsonObject -> {
        // Exact BCP 47 tag, base language, English, then the first nonblank supplied value.
        fun named(tag: String) = entries.firstOrNull { it.key.equals(tag, ignoreCase = true) }
            ?.value.plainText()?.takeIf(String::isNotBlank)
        named(locale.toLanguageTag()) ?: named(locale.language) ?: named("en")
            ?: values.firstNotNullOfOrNull { it.plainText()?.takeIf(String::isNotBlank) }.orEmpty()
    }
    else -> ""
}
private fun JsonElement?.objects(): List<JsonObject> = (this as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
private fun JsonObject.relations(): List<String> = when (val value = get("rel")) {
    is JsonArray -> value.mapNotNull { it.plainText() }
    else -> listOfNotNull(value.plainText())
}
