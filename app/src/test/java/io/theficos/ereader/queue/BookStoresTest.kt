package io.theficos.ereader.queue

import com.google.common.truth.Truth.assertThat
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Test

class BookStoresTest {
    @Test fun reservedCharactersAndUnicodeStayInsideOneQueryParameter() {
        val title = "À la recherche + città? 幸福 &tag=other#50% / C++"
        val keys = mapOf(
            BookStore.KOBO to "query", BookStore.EBOOKS to "term", BookStore.CASA to "query",
            BookStore.EPAGINE to "mots_recherche", BookStore.THALIA to "sq", BookStore.AMAZON to "k",
        )
        for (shop in BookStore.entries) {
            val url = shop.searchUrl(title, "ES").toHttpUrl()
            assertThat(url.isHttps).isTrue()
            assertThat(url.fragment).isNull()
            if (shop.manualSearch) {
                assertThat(shop).isEqualTo(BookStore.UNILIBRO)
                assertThat(url.toString()).isEqualTo("https://www.unilibro.it/ebooks")
            } else {
                val key = keys.getValue(shop)
                assertThat(url.queryParameterValues(key)).containsExactly(title)
                val format = when (shop) {
                    BookStore.KOBO -> "fcmedia" to "Book"
                    BookStore.AMAZON -> "i" to "digital-text"
                    BookStore.EPAGINE -> "base" to "ebook"
                    else -> null
                }
                assertThat(url.queryParameterNames).containsExactlyElementsIn(listOfNotNull(key, format?.first))
                if (format != null) assertThat(url.queryParameter(format.first)).isEqualTo(format.second)
            }
        }
    }

    @Test fun storefrontsUseOnlySupportedRegions() {
        for (country in listOf("IT", "ES", "FR", "DE", "GB", "US", "it.example/alt")) {
            val region = if (country.length == 2) country.lowercase() else "us"
            val domain = mapOf("gb" to "co.uk", "us" to "com")[region] ?: region
            val language = if (region in listOf("gb", "us")) "en" else region
            assertThat(BookStore.KOBO.searchUrl("Book", country)).isEqualTo(
                "https://www.kobo.com/$region/$language/search?fcmedia=Book&query=Book")
            assertThat(BookStore.EBOOKS.searchUrl("Book", country)).isEqualTo(
                "https://www.ebooks.com/en-$region/searchapp/searchresults.net?term=Book")
            assertThat(BookStore.AMAZON.searchUrl("Book", country)).isEqualTo(
                "https://www.amazon.$domain/s?i=digital-text&k=Book")
        }
        assertThat(BookStore.CASA.searchUrl("Book", "US")).isEqualTo("https://www.casadellibro.com/?query=Book")
        assertThat(BookStore.THALIA.searchUrl("Book", "US")).isEqualTo("https://www.thalia.de/suche?sq=Book")
        assertThat(BookStore.EPAGINE.searchUrl("Book", "US")).isEqualTo(
            "https://www.epagine.fr/listeliv.php?base=ebook&mots_recherche=Book")
    }
}
