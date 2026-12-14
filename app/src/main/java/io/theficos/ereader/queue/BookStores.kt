package io.theficos.ereader.queue

import okhttp3.HttpUrl.Companion.toHttpUrl

/** Public storefronts opened by the reader. No affiliate parameters or automated requests. */
internal enum class BookStore(val label: String, val manualSearch: Boolean = false) {
    KOBO("Kobo"),
    EBOOKS("eBooks.com"),
    UNILIBRO("Unilibro", manualSearch = true),
    CASA("Casa del Libro"),
    EPAGINE("ePagine"),
    THALIA("Thalia"),
    AMAZON("Amazon Kindle");

    fun searchUrl(query: String, country: String): String {
        val region = storeCountry(country).lowercase()
        fun search(base: String, parameter: String) =
            base.toHttpUrl().newBuilder().addQueryParameter(parameter, query).build().toString()

        return when (this) {
            KOBO -> {
                val language = if (region == "gb" || region == "us") "en" else region
                search("https://www.kobo.com/$region/$language/search?fcmedia=Book", "query")
            }
            EBOOKS -> search("https://www.ebooks.com/en-$region/searchapp/searchresults.net", "term")
            // Unilibro's search form requires POST. A GET with the title redirects to the homepage.
            UNILIBRO -> "https://www.unilibro.it/ebooks"
            CASA -> search("https://www.casadellibro.com/", "query")
            EPAGINE -> search("https://www.epagine.fr/listeliv.php?base=ebook", "mots_recherche")
            THALIA -> search("https://www.thalia.de/suche", "sq")
            AMAZON -> {
                val domain = when (region) {
                    "gb" -> "co.uk"
                    "us" -> "com"
                    else -> region
                }
                search("https://www.amazon.$domain/s?i=digital-text", "k")
            }
        }
    }
}
