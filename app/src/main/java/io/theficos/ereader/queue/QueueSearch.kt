package io.theficos.ereader.queue

import io.theficos.ereader.auth.CatalogSession
import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.data.opds.OpdsClient
import io.theficos.ereader.data.opds.OpdsFeed
import io.theficos.ereader.data.opds.OpdsSearchLink
import io.theficos.ereader.di.AppContainer
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class SearchResult(
    val candidates: List<QueueEdition>,
    val incomplete: Boolean = false,
    val confirm: Boolean = false,
)

internal suspend fun searchQueue(container: AppContainer, item: QueueItem): SearchResult {
    val credentials = container.credentialStore
    val session = credentials.catalogSession() ?: return SearchResult(emptyList())
    val catalogs = credentials.catalogs.value
    val locale = container.appContext.resources.configuration.locales[0]
    val templates = container.openCatalogs.mapNotNull { c -> c.search?.let { c.url to it } }.toMap()
    return searchCatalogs(
        item, catalogs, locale, templates,
        current = { catalog ->
            credentials.getAccount() == session.account && session.catalogs.any { it == catalog.catalog } &&
                credentials.catalogs.value.any { it.id == catalog.id && it.catalog == catalog.catalog }
        },
    ) { catalog ->
        // Bind the login for this catalog without changing the catalog visible in the UI.
        val endpoint = requireNotNull(catalog.catalog)
        val bound = CatalogSession(listOf(endpoint), endpoint, session.account)
        OpdsClient(
            container.opdsHttp.catalogHttpFor(bound).newBuilder().callTimeout(25, TimeUnit.SECONDS).build(),
            searchFallbacks = { templates.values.toList() },
            gutenbergFallback = container.gutenbergFallback,
            locale = { locale },
        )
    }
}

private const val MAX_PAGES = 3
private const val MAX_CHOICES = 12

/** Search only saved catalogs. A failure at one source must not discard matches from the others. */
internal suspend fun searchCatalogs(
    item: QueueItem,
    catalogs: List<SavedCatalog>,
    locale: Locale,
    templates: Map<String, String> = emptyMap(),
    current: (SavedCatalog) -> Boolean = { true },
    clientFor: (SavedCatalog) -> OpdsClient,
): SearchResult {
    val title = searchWords(item.title)
    if (title.isEmpty()) return SearchResult(emptyList())
    val author = authorKey(item.author)
    val hits = mutableListOf<QueueEdition>()
    var incomplete = false
    for (catalog in catalogs) {
        val home = catalog.catalog?.baseUrl ?: continue
        if (catalog.needsLogin || !current(catalog)) continue
        val origin = home.toHttpUrlOrNull() ?: continue
        val client = clientFor(catalog)
        val seen = mutableSetOf<String>()
        suspend fun page(url: String): OpdsFeed? {
            currentCoroutineContext().ensureActive()
            if (!current(catalog) || !seen.add(url)) return null
            // A background search should not send the reader's title to an unrelated service.
            val address = url.toHttpUrlOrNull() ?: return null
            if (address.scheme != origin.scheme || address.host != origin.host || address.port != origin.port) return null
            val feed = client.fetch(url)
            if (!current(catalog)) return null
            for (book in feed.publications) {
                val bookTitle = searchWords(book.title)
                val bookAuthor = authorKey(book.author)
                if (author.isNotEmpty() && bookAuthor.isNotEmpty() && author != bookAuthor) continue
                // Subtitle variations can be offered for review, never selected automatically.
                val subtitle = author.isNotEmpty() && author == bookAuthor &&
                    (bookTitle.startsWith("$title ") || title.startsWith("$bookTitle "))
                if (bookTitle != title && !subtitle) continue
                val href = book.epubDownloadHref.toHttpUrlOrNull() ?: continue
                if (href.username.isNotEmpty() || href.password.isNotEmpty()) continue
                hits += queueEdition(catalog, book)
            }
            return feed
        }
        try {
            val root = page(home) ?: continue
            val search = root.searchLink ?: templates[home]?.let { OpdsSearchLink(it, home, false) }
            var next = if (search == null) root.nextHref else {
                currentCoroutineContext().ensureActive()
                if (!current(catalog)) continue
                client.resolveSearchUrl(search, item.title.trim())
            }
            // Bound pagination even on feeds with cyclic or endless next links.
            while (next != null && seen.size <= MAX_PAGES) {
                next = page(next)?.nextHref
            }
            if (next != null && next !in seen) incomplete = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            incomplete = true
        }
    }
    val valid = catalogs.filter(current).map { it.id }.toSet()
    val choices = hits.filter { it.catalogId in valid }
        .distinctBy { it.catalogId to it.url }
        .sortedByDescending { primaryLanguage(it.language) == locale.language }
    val exact = choices.filter {
        searchWords(it.title) == title && author.isNotEmpty() && authorKey(it.author) == author
    }
    val preferred = exact.filter { primaryLanguage(it.language) == locale.language }
    val automatic = preferred.singleOrNull() ?: exact.singleOrNull()?.takeIf { it.language.isNullOrBlank() }
    if (automatic != null) return SearchResult(listOf(automatic), incomplete)
    return SearchResult(choices.take(MAX_CHOICES), incomplete, confirm = choices.isNotEmpty())
}

private val marks = Regex("""\p{M}+""")
private val separators = Regex("""[^\p{L}\p{N}]+""")
private val lifeDates = Regex(""",\s*\d{4}\s*[-–]\s*\d{0,4}$""")

/** Lowercase words without accents or punctuation, so names match however they were typed. */
internal fun searchWords(raw: String): String =
    Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        .replace(marks, "").replace(separators, " ").trim()

private fun authorKey(author: String?): String {
    val name = author.orEmpty().trim().replace(lifeDates, "")
    val parts = name.split(',')
    return searchWords(if (parts.size == 2) parts[1] + " " + parts[0] else name)
}

private fun primaryLanguage(tag: String?): String? =
    tag?.trim()?.replace('_', '-')?.let { Locale.forLanguageTag(it).language }
