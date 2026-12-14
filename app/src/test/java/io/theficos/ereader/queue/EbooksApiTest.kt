package io.theficos.ereader.queue

import com.google.common.truth.Truth.assertThat
import java.io.IOException
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertThrows
import org.junit.Test

class EbooksApiTest {
    private val page = "https://www.ebooks.com/en-us/book/123/jane-eyre/charlotte-bront/"

    private fun book(
        url: String = page,
        drm: String = "null",
        epub: Boolean = true,
        pdf: Boolean = false,
    ) = """{"title":"Jane Eyre","authors":[{"name":"Charlotte Brontë"}],
        "storefrontUrl":"$url","drm":$drm,"formats":{"epub":$epub,"pdf":$pdf}}"""

    private fun offers(vararg books: String) =
        parseEbooks("""{"results":[${books.joinToString(",")}]}""".toResponseBody(), "US")

    @Test fun readsPriceAndEditionIsbnsWithoutInferringMissingPrices() {
        fun listing(price: String) = book().dropLast(1) +
            ""","isbns":["9788898790586","invalid"],"price":$price}"""
        val result = offers(
            listing("""{"countryCode":"US","localisedValue":"US$4.99"}"""),
            listing("""{"currency":"USD","value":0}"""),
            listing("""{"countryCode":"GB","localisedValue":"£3"}"""),
            book(),
        )
        assertThat(result.map { it.price }).containsExactly("US$4.99", "0 USD", null, null).inOrder()
        assertThat(result.first().isbns).containsExactly("9788898790586")
    }

    @Test fun onlyCountryAndStructuredTitleAndAuthorReachStore() {
        val request = ebooksRequest(" Jane & Eyre?author=# ", " Brontë ", "it")
        assertThat(request.url.host).isEqualTo("api.ebooks.com")
        assertThat(request.url.isHttps).isTrue()
        assertThat(request.url.encodedPath).isEqualTo("/v2/IT/book/search")
        assertThat(request.url.queryParameterNames).containsExactly("title", "author")
        assertThat(request.url.queryParameter("title")).isEqualTo("Jane & Eyre?author=#")
        assertThat(request.url.queryParameter("author")).isEqualTo("Brontë")
        assertThat(ebooksRequest("Jane", null, "ES").url.queryParameterNames).containsExactly("title")
        assertThat(request.headers.size).isEqualTo(0)
        assertThrows(IllegalArgumentException::class.java) { ebooksRequest("Jane", null, "../") }
        assertThrows(IllegalArgumentException::class.java) { ebooksRequest("  ", null, "ES") }
    }

    @Test fun onlyExplicitEpubOnlySignalsEstablishUnrestrictedOrWatermarkedStatus() {
        val marked = """{"drmFreeAvailable":true,"drmFreeType":"Watermarked"}"""
        val result = offers(
            book(epub = false, pdf = true),
            book(drm = """{"drmFreeAvailable":false}""", pdf = true),
            book(),
            book(drm = marked, pdf = true),
            book(drm = marked),
            book(drm = """{"drmFreeAvailable":true}"""),
        )
        assertThat(result.map { it.protection }).containsExactly(
            OfferProtection.WATERMARK, OfferProtection.FREE, OfferProtection.UNKNOWN,
            OfferProtection.UNKNOWN, OfferProtection.RESTRICTED,
        ).inOrder()
        assertThat(result[1]).isEqualTo(EbooksOffer("Jane Eyre", "Charlotte Brontë", page, OfferProtection.FREE))
    }

    @Test fun prioritizesCompatibleEditionsBeforeLimitingResults() {
        val restricted = book(drm = """{"drmFreeAvailable":false}""")
        val results = offers(*Array(6) { restricted }, book(drm = """{"drmFreeAvailable":true}"""))
        assertThat(results).hasSize(5)
        assertThat(results.first().protection).isEqualTo(OfferProtection.FREE)
    }

    @Test fun onlyStorefrontBookPagesAreOffered() {
        val invalid = listOf(
            page.replace("en-us", "en-gb"),
            page.replace("https:", "http:"),
            page.replace("www.", "other."),
            page.replace(".com/", ".com.example/"),
            page.replace(".com/", ".com:1234/"),
            page.replace("www.", "someone@www."),
            page.replace("/book/", "/cart/"),
            "$page?go=other",
        )
        assertThat(offers(*invalid.map { book(it) }.toTypedArray())).isEmpty()
    }

    @Test fun oversizedStreamAndInvalidResponseAreErrorsNotEmptyResults() {
        val source = Buffer().writeUtf8(" ".repeat(512 * 1024 + 1))
        assertThrows(IOException::class.java) { parseEbooks(source.asResponseBody(), "US") }
        assertThrows(NoSuchElementException::class.java) { parseEbooks("{}".toResponseBody(), "US") }
        assertThat(offers()).isEmpty()
    }
}
