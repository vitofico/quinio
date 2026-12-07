package io.theficos.ereader.ui.catalog

import android.net.Uri
import java.net.URLEncoder

/** The catalogs with a language search operator declare their available codes in the registry. */
internal class CatalogLanguageFilter(
    val languages: List<String>,
    private val home: String,
    private val searchTemplate: String,
    feedUrl: String,
) {
    private val query = Uri.parse(feedUrl).takeIf { it.isHierarchical && it.host == Uri.parse(home).host }
        ?.getQueryParameter("query").orEmpty().trim()
    private val firstTerm = query.substringBefore(' ')
    val selected = firstTerm.removePrefix("l.").takeIf { firstTerm.startsWith("l.") && it in languages }
    val terms = if (selected == null) query else query.removePrefix(firstTerm).trimStart()

    fun destination(language: String?, terms: String = this.terms): String {
        val query = listOfNotNull(language?.let { "l.$it" }, terms.trim().ifEmpty { null }).joinToString(" ")
        return if (query.isEmpty()) home else searchTemplate.replace("{searchTerms}", URLEncoder.encode(query, "UTF-8"))
    }
}

internal fun List<OpenCatalog>.languageFilter(home: String, feedUrl: String): CatalogLanguageFilter? {
    val address = Uri.parse(home)
    val catalog = firstOrNull {
        val url = Uri.parse(it.url)
        it.languageFilters.isNotEmpty() && url.host == address.host && url.scheme == address.scheme && url.port == address.port
    } ?: return null
    val template = catalog.search ?: return null
    return CatalogLanguageFilter(catalog.languageFilters, home, template, feedUrl)
}
