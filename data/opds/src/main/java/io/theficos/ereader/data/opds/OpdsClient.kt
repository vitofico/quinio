package io.theficos.ereader.data.opds

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.readium.r2.opds.OPDS1Parser
import org.readium.r2.shared.util.AbsoluteUrl
import java.io.IOException
import java.net.URLEncoder
import org.w3c.dom.Document
import org.w3c.dom.Element

/** A catalog answered with a non-success HTTP status. */
class OpdsHttpException(val code: Int, message: String) : IllegalArgumentException(message)

/** An address answered with more than a page of a catalog can hold, such as a book or an endless stream. */
class OpdsTooLargeException : IllegalArgumentException("Too large for a catalog page")

private const val MAX_FEED_BYTES = 16L * 1024 * 1024
private const val MAX_SEARCH_DESCRIPTION_BYTES = 1024L * 1024

private fun ResponseBody.bytesUpTo(limit: Long): ByteArray {
    if (contentLength() > limit || source().request(limit + 1)) throw OpdsTooLargeException()
    return source().readByteArray()
}

class OpdsClient(
    private val okHttp: OkHttpClient,
    /**
     * Absolute `{searchTerms}` templates to search with when a catalog's own OpenSearch
     * description cannot be read, matched to it by host. Project Gutenberg's feeds link a
     * description that answers 404, so its template comes from `open-catalogs.json`.
     */
    private val searchFallbacks: () -> List<String> = { emptyList() },
    private val gutenbergFallback: GutenbergFallback? = null,
    private val locale: () -> java.util.Locale = { java.util.Locale.getDefault() },
) {
    suspend fun fetch(absoluteUrl: String): OpdsFeed = withContext(Dispatchers.IO) {
        val url = absoluteUrl.toHttpUrl()
        if (gutenbergFallback?.isSnapshotPage(url) == true) {
            return@withContext gutenbergFallback.feed(url)
                ?: throw IllegalArgumentException("Invalid Gutenberg snapshot query")
        }
        val request = Request.Builder().url(url).header("Accept", OPDS_ACCEPT).build()
        var signed = false
        val page = try {
            okHttp.newCall(request).await { response ->
                signed = response.request.header("Authorization") != null
                if (!response.isSuccessful) {
                    throw OpdsHttpException(response.code, "OPDS fetch ${response.code} for ${redactUrl(absoluteUrl)}")
                }
                Page(response.request.url, response.header("Content-Type").orEmpty(), response.body!!.bytesUpTo(MAX_FEED_BYTES))
            }
        } catch (failure: OpdsHttpException) {
            if (failure.code == 504 && gutenbergFallback != null && !signed) {
                try {
                    gutenbergFallback.feed(url)?.let { feed -> return@withContext feed }
                } catch (_: IOException) {
                    // Surface the original upstream error if no snapshot is available.
                }
            }
            throw failure
        }
        parse(page)
    }

    private class Page(val url: HttpUrl, val contentType: String, val bytes: ByteArray)

    private fun parse(page: Page): OpdsFeed {
        val bytes = page.bytes
        val responseUrl = page.url.toString()
        val mediaType = page.contentType.substringBefore(';').trim().lowercase()
        if (mediaType in setOf("application/opds+json", "application/opds-publication+json", "application/json") ||
            looksLikeJsonObject(bytes)
        ) {
            val jsonFeed = parseOpds2(bytes, page.url, locale())
            return jsonFeed.copy(
                publications = dedupeByDownloadHref(jsonFeed.publications.map { book ->
                    book.copy(webUrl = book.webUrl ?: deriveCalibreWebDetailUrl(book.epubDownloadHref),
                        calibreBookId = extractCalibreBookId(book.epubDownloadHref))
                }),
                latestHref = jsonFeed.latestHref ?: jsonFeed.navigation.firstOrNull { link -> isLatestByAddress(link.href) }?.href,
            )
        }
        val baseUrl = AbsoluteUrl(responseUrl)
            ?: error("Not an absolute URL: ${redactUrl(responseUrl)}")
        val parsed = OPDS1Parser.parse(bytes, baseUrl)
        val feed = parsed.feed ?: error("Parsed OPDS payload had no feed")
        // Readium silently drops links whose href contains template chars like `{searchTerms}`,
        // so we always look for rel="search" ourselves from the raw XML.
        val supplemental = parseXmlOrNull(bytes)
        val searchLink = parseSearchLink(supplemental, responseUrl)
        val feedLinks = parseFeedLinks(supplemental, page.url)
        val extras = supplementalEntries(supplemental, page.url)
        val books = feed.publications.mapNotNull { pub ->
            val epubLink = pub.links.firstOrNull { link ->
                link.rels.any { isAcquisitionRel(it) } &&
                    isEpubMediaType(link.mediaType.toString())
            } ?: return@mapNotNull null
            val absoluteEpubHref = absolutize(responseUrl, epubLink.href.toString())
            val fields = extras[absoluteEpubHref]
            val authors = pub.metadata.authors.map { it.name }.filter(String::isNotBlank)
            OpdsPublication(
                title = cleanEntryTitle(pub.metadata.title.orEmpty()),
                author = authors.firstOrNull(),
                authors = authors,
                epubDownloadHref = absoluteEpubHref,
                coverUrl = fields?.cover,
                description = fields?.description,
                webUrl = fields?.web
                    ?: deriveCalibreWebDetailUrl(absoluteEpubHref),
                opdsDcId = fields?.identifier,
                language = fields?.language,
                calibreBookId = extractCalibreBookId(absoluteEpubHref),
                entryId = pub.metadata.identifier?.takeIf { id -> id.isNotBlank() },
            )
        }
        return OpdsFeed(
            title = feed.metadata.title,
            navigation = feed.navigation.map { link ->
                OpdsNavigationLink(
                    title = link.title.orEmpty(),
                    href = absolutize(responseUrl, link.href.toString()),
                )
            },
            publications = dedupeByDownloadHref(books),
            withoutEpub = feed.publications.size - books.size,
            searchLink = searchLink,
            latestHref = parseLatestHref(supplemental, responseUrl),
            facets = feedLinks.mapNotNull { (link, href) ->
                if (link.getAttribute("rel") != "http://opds-spec.org/facet") return@mapNotNull null
                val title = link.getAttribute("title").trim().ifEmpty { return@mapNotNull null }
                OpdsFacet(
                    title = title,
                    href = href,
                    group = link.getAttributeNS(OPDS_NAMESPACE, "facetGroup").trim().ifEmpty { null },
                    active = link.getAttributeNS(OPDS_NAMESPACE, "activeFacet") == "true",
                )
            },
            nextHref = feedLinks.firstOrNull { (link, _) -> link.getAttribute("rel") == "next" }?.second,
            previousHref = feedLinks.firstOrNull { (link, _) -> link.getAttribute("rel") in setOf("previous", "prev") }?.second,
        )
    }

    suspend fun resolveSearchUrl(link: OpdsSearchLink, query: String): String {
        // Substitute {searchTerms} into the raw template *before* absolutising,
        // otherwise URL resolution percent-encodes the braces and the substitution misses.
        val rawTemplate = if (link.isDescription) describedTemplate(link.href) else link.href
        return absolutize(link.baseUrl, applyTemplate(rawTemplate, query))
    }

    private suspend fun describedTemplate(descriptionUrl: String): String =
        try {
            fetchSearchTemplate(descriptionUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val host = descriptionUrl.toHttpUrlOrNull()?.host ?: throw e
            searchFallbacks().firstOrNull { it.toHttpUrlOrNull()?.host == host } ?: throw e
        }

    /**
     * Collapse entries that offer the same file, keeping the LAST of each.
     *
     * Kavita injects a "Continue Reading from: …" copy of the chapter you are
     * part-way through at the top of a series feed, pointing at the same
     * acquisition href as the chapter's own entry further down. Two tiles for
     * one book is the mild symptom; the sharp one is that the catalog grid keys
     * its items by that href, and Compose's lazy layouts require item keys to
     * be unique.
     *
     * Last-wins because the duplicate is the injected one: keeping the natural
     * entry preserves both its position in the feed and its undecorated title.
     */
    private fun dedupeByDownloadHref(publications: List<OpdsPublication>): List<OpdsPublication> {
        if (publications.size < 2) return publications
        val byHref = LinkedHashMap<String, OpdsPublication>(publications.size)
        for (pub in publications) {
            // Re-putting an existing key overwrites the value while keeping the
            // ORIGINAL insertion position, which would hold the duplicate at the
            // injected entry's slot. Remove first so it lands in its own place.
            byHref.remove(pub.epubDownloadHref)
            byHref[pub.epubDownloadHref] = pub
        }
        return byHref.values.toList()
    }

    private data class EntryFields(
        val cover: String?, val web: String?, val description: String?, val identifier: String?, val language: String?,
    )

    /** Readium chooses the acquisition. Every EPUB in an entry shares the same supplemental fields. */
    private fun supplementalEntries(doc: Document?, base: HttpUrl): Map<String, EntryFields> {
        val entries = doc?.getElementsByTagNameNS(ATOM_NAMESPACE, "entry") ?: return emptyMap()
        val byUrl = mutableMapOf<String, EntryFields>()
        for (i in 0 until entries.length) {
            val entry = entries.item(i) as Element
            val links = entry.getElementsByTagNameNS(ATOM_NAMESPACE, "link")
            val downloads = mutableSetOf<String>()
            var thumbnail: String? = null
            var image: String? = null
            var web: String? = null
            for (j in 0 until links.length) {
                val link = links.item(j) as Element
                val rel = link.getAttribute("rel")
                val type = link.getAttribute("type")
                val href = link.getAttribute("href").trim()
                if (href.isEmpty()) continue
                val url = base.resolve(href)?.toString() ?: continue
                when {
                    isAcquisitionRel(rel) && isEpubMediaType(type) -> downloads.add(url)
                    (rel == THUMBNAIL_REL || rel == SHORT_THUMBNAIL_REL) && isFetchableCoverHref(href) -> thumbnail = url
                    rel == IMAGE_REL && isFetchableCoverHref(href) -> image = url
                    rel == "alternate" && type == "text/html" -> web = url
                }
            }
            if (downloads.isEmpty()) continue
            val description = (firstNonBlankChildText(entry, ATOM_NAMESPACE, "summary")
                ?: firstNonBlankChildText(entry, ATOM_NAMESPACE, "content"))
                ?.let(::plainDescription)
            val identifier = firstNonBlankChildText(entry, DC_TERMS_NS, "identifier")
                ?: firstNonBlankChildText(entry, DC_ELEMENTS_NS, "identifier")
            val language = firstNonBlankChildText(entry, DC_TERMS_NS, "language")
                ?: firstNonBlankChildText(entry, DC_ELEMENTS_NS, "language")
            for (url in downloads) {
                // Duplicate entries may provide only part of the metadata. Last supplied field wins.
                val previous = byUrl[url]
                byUrl[url] = EntryFields(thumbnail ?: image ?: previous?.cover, web ?: previous?.web,
                    description ?: previous?.description, identifier ?: previous?.identifier, language ?: previous?.language)
            }
        }
        return byUrl
    }

    /**
     * Calibre-web's OPDS feeds don't include a `rel=alternate type=text/html` link, but the
     * epub acquisition href follows the pattern `<origin>/opds/download/<book_id>/<format>`.
     * The web detail page lives at `<origin>/book/<book_id>`. This best-effort derivation
     * lets long-press → "Open in calibre-web" work without a spec-compliant alternate link.
     * Returns null for non-calibre-web feeds (the URL doesn't match the pattern).
     */
    private fun deriveCalibreWebDetailUrl(absoluteEpubHref: String): String? {
        val match = CALIBRE_DOWNLOAD_REGEX.find(absoluteEpubHref) ?: return null
        val bookId = match.groupValues[1]
        val origin = absoluteEpubHref.substring(0, match.range.first)
        return "$origin/book/$bookId"
    }

    /** Extract the numeric book id from a calibre-web acquisition href. Null on non-match. */
    private fun extractCalibreBookId(absoluteEpubHref: String): String? =
        CALIBRE_DOWNLOAD_REGEX.find(absoluteEpubHref)?.groupValues?.get(1)

    private fun firstNonBlankChildText(
        entry: org.w3c.dom.Element,
        ns: String,
        name: String,
    ): String? {
        val list = entry.getElementsByTagNameNS(ns, name)
        for (i in 0 until list.length) {
            val text = (list.item(i) as org.w3c.dom.Element).textContent?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        return null
    }

    private fun parseFeedLinks(doc: Document?, feedUrl: HttpUrl): List<Pair<Element, String>> {
        val root = doc?.documentElement?.takeIf { it.localName == "feed" } ?: return emptyList()
        val rootBase = feedUrl.resolve(root.getAttributeNS(XML_NAMESPACE, "base")) ?: return emptyList()
        return buildList {
            val children = root.childNodes
            for (i in 0 until children.length) {
                val link = children.item(i) as? Element ?: continue
                if (link.localName != "link" || link.namespaceURI != root.namespaceURI) continue
                val href = link.getAttribute("href").trim().takeIf { it.isNotEmpty() } ?: continue
                val linkBase = rootBase.resolve(link.getAttributeNS(XML_NAMESPACE, "base")) ?: continue
                val target = linkBase.resolve(href) ?: continue
                if (target.username.isNotEmpty() || target.password.isNotEmpty()) continue
                add(link to target.toString())
            }
        }
    }

    /** See [OpdsFeed.latestHref]. */
    private fun parseLatestHref(doc: Document?, feedUrl: String): String? {
        if (doc == null) return null
        var byPath: String? = null
        val links = doc.getElementsByTagNameNS(ATOM_NAMESPACE, "link")
        for (i in 0 until links.length) {
            val el = links.item(i) as org.w3c.dom.Element
            val parent = el.parentNode?.localName
            if (parent != "feed" && parent != "entry") continue
            if (!el.getAttribute("type").startsWith("application/atom+xml")) continue
            val href = el.getAttribute("href").takeIf { it.isNotBlank() } ?: continue
            val absolute = absolutize(feedUrl, href)
            if (el.getAttribute("rel") == SORT_NEW_REL) return absolute
            if (byPath == null && parent == "entry" && isLatestByAddress(absolute)) byPath = absolute
        }
        return byPath
    }

    private fun isLatestByAddress(address: String): Boolean {
        val url = address.toHttpUrlOrNull() ?: return false
        return url.pathSegments.lastOrNull { it.isNotEmpty() } in LATEST_PATHS ||
            url.queryParameter("sort_order") == "release_date"
    }

    private fun parseSearchLink(doc: Document?, feedUrl: String): OpdsSearchLink? {
        if (doc == null) return null
        val links = doc.getElementsByTagNameNS("http://www.w3.org/2005/Atom", "link")
        for (i in 0 until links.length) {
            val el = links.item(i) as org.w3c.dom.Element
            // Only top-level feed links, not entry links.
            if (el.parentNode?.localName != "feed") continue
            if (el.getAttribute("rel") != "search") continue
            val href = el.getAttribute("href").takeIf { it.isNotBlank() } ?: continue
            val type = el.getAttribute("type")
            val isDescription = type.startsWith("application/opensearchdescription+xml")
            return if (isDescription) {
                val absolute = absolutize(feedUrl, href)
                OpdsSearchLink(href = absolute, baseUrl = absolute, isDescription = true)
            } else {
                OpdsSearchLink(href = href, baseUrl = feedUrl, isDescription = false)
            }
        }
        return null
    }

    private suspend fun fetchSearchTemplate(descriptionUrl: String): String = withContext(Dispatchers.IO) {
        val bytes = okHttp.newCall(Request.Builder().url(descriptionUrl).build()).await { response ->
            require(response.isSuccessful) {
                "OpenSearch description fetch ${response.code} for ${redactUrl(descriptionUrl)}"
            }
            response.body!!.bytesUpTo(MAX_SEARCH_DESCRIPTION_BYTES)
        }
        val doc = parseXmlOrNull(bytes)
            ?: error("OpenSearch description is not valid XML")
        val urls = doc.getElementsByTagNameNS("http://a9.com/-/spec/opensearch/1.1/", "Url")
        var atomTemplate: String? = null
        var fallbackTemplate: String? = null
        for (i in 0 until urls.length) {
            val el = urls.item(i) as org.w3c.dom.Element
            val template = el.getAttribute("template").takeIf { t -> t.isNotBlank() } ?: continue
            if (!template.contains("{searchTerms}")) continue
            val type = el.getAttribute("type")
            if (type.startsWith("application/atom+xml")) {
                atomTemplate = template; break
            }
            if (fallbackTemplate == null) fallbackTemplate = template
        }
        atomTemplate ?: fallbackTemplate
            ?: error("OpenSearch description has no Url template with {searchTerms}")
    }

    private fun applyTemplate(template: String, query: String): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val uriEncoded = encoded.replace("+", "%20")
        val expanded = QUERY_TEMPLATE.replace(template) { match ->
            val field = match.groupValues[2].split(',').firstOrNull { it == "query" || it == "searchTerms" }
            if (field == null) "" else "${match.groupValues[1]}$field=$uriEncoded"
        }.replace("{query}", uriEncoded)
            .replace("{searchTerms}", encoded)
            .replace("{searchTerms?}", encoded)
        // Clear optional OpenSearch variables after preserving optional searchTerms.
        return OPTIONAL_PARAM.replace(expanded, "")
    }

    private fun absolutize(base: String, href: String): String {
        if (href.startsWith("http://") || href.startsWith("https://")) return href
        val baseUrl = base.toHttpUrl()
        val resolved = baseUrl.resolve(href) ?: return href
        return resolved.toString()
    }

    private companion object {
        private const val OPDS_NAMESPACE = "http://opds-spec.org/2010/catalog"
        private const val XML_NAMESPACE = "http://www.w3.org/XML/1998/namespace"
        private val QUERY_TEMPLATE = Regex("""\{([?&])([^}]+)\}""")
        private val OPTIONAL_PARAM = Regex("""\{[^{}]+\?\}""")
        private val CALIBRE_DOWNLOAD_REGEX = Regex("""/opds/download/(\d+)/[^/?]+/?(?:\?.*)?$""")
        private const val DC_TERMS_NS = "http://purl.org/dc/terms/"
        private const val DC_ELEMENTS_NS = "http://purl.org/dc/elements/1.1/"

        private const val SORT_NEW_REL = "http://opds-spec.org/sort/new"
        /**
         * Last path segments of a newest-books navigation entry, for servers with no sort/new
         * link: Calibre-Web's `/opds/new`, Kavita's `/recently-added`, and the calibre content
         * server's `/opds/navcatalog/4f6e6577657374` (hex of its internal "Onewest" key).
         * Project Gutenberg's Latest entry is matched by its `sort_order=release_date` query instead.
         */
        private val LATEST_PATHS = setOf("new", "recently-added", "4f6e6577657374")

        private const val THUMBNAIL_REL = "http://opds-spec.org/image/thumbnail"

        /** Non-standard short form, emitted by Flibusta among others. */
        private const val SHORT_THUMBNAIL_REL = "http://opds-spec.org/thumbnail"
        private const val IMAGE_REL = "http://opds-spec.org/image"

        /**
         * A `data:` cover is unusable here: OkHttp cannot resolve or request a
         * non-HTTP scheme, Coil has no `data:` fetcher, and Gutenberg inlines
         * several kilobytes of base64 per navigation entry. Drop them rather
         * than carrying them through the model to a guaranteed fallback tile.
         */
        fun isFetchableCoverHref(href: String): Boolean =
            !href.startsWith("data:", ignoreCase = true)
    }
}
