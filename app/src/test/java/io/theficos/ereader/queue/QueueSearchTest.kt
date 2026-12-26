package io.theficos.ereader.queue

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.data.opds.OpdsClient
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test

class QueueSearchTest {
    @Test fun boundedSearchWithAnotherPageIsIncomplete() = runTest {
        var count = 0
        val http = client { feed(link = """{"rel":"next","href":"/page-${++count}"}""") }
        val result = searchCatalogs(request, listOf(first), Locale.ITALIAN) { http }
        assertThat(result.incomplete).isTrue()
        assertThat(count).isEqualTo(4)
    }

    private val request = QueueItem("I promessi sposi", "Alessandro Manzoni")
    private val first = catalog("one")
    private val second = catalog("two")
    private val search = """{"rel":"search","href":"/find?q={searchTerms}"}"""

    private fun catalog(id: String) =
        SavedCatalog(id, id, AccountCredentials.OpdsOnly("https://$id.example/books"))

    private fun book(
        path: String = "/book.epub",
        author: String = "Manzoni, Alessandro, 1785-1873",
        title: String = "I PROMESSI SPOSI",
        language: String = "it-IT",
    ) = """{"metadata":{"title":"$title","author":"$author","language":"$language"},
           "links":[{"href":"$path","type":"application/epub+zip","rel":"http://opds-spec.org/acquisition"}]}"""

    private fun feed(vararg books: String, link: String = "") =
        """{"metadata":{"title":"Books"},"links":[$link],"publications":[${books.joinToString(",")}]}"""

    private fun client(reply: (HttpUrl) -> String) = OpdsClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(reply(request.url).toResponseBody()).build()
        }.build(),
    )

    @Test fun searchesSavedCatalogsAndPrefersMatchingLanguageAcrossPages() = runTest {
        val calls = mutableListOf<HttpUrl>()
        val http = client { url ->
            calls += url
            when {
                url.encodedPath == "/books" -> feed(link = search)
                url.host == "one.example" -> feed(book(language = "de"))
                url.encodedPath == "/find" -> feed(book(author = "Other"), link = """{"rel":"next","href":"/p2"}""")
                else -> feed(book(), link = """{"rel":"next","href":"/p2"}""")
            }
        }
        val answer = searchCatalogs(request, listOf(first, second), Locale.ITALIAN) { http }
        assertThat(calls.map { it.encodedPath }).containsExactly("/books", "/find", "/books", "/find", "/p2").inOrder()
        assertThat(calls[1].queryParameter("q")).isEqualTo(request.title)
        assertThat(answer.confirm).isFalse()
        assertThat(answer.incomplete).isFalse()
        val match = answer.candidates.single()
        assertThat(match.catalogId).isEqualTo(second.id)
        assertThat(match.catalogKey).isEqualTo(queueCatalogKey(second))
        assertThat(match.language).isEqualTo("it-IT")
        assertThat(match.url).isEqualTo("https://two.example/book.epub")
    }

    @Test fun sameLanguageEditionsNeedChoiceAndDuplicateUrlsCollapse() = runTest {
        val http = client { feed(book(), book(), book("/other.epub")) }
        val result = searchCatalogs(request, listOf(first), Locale.ITALIAN) { http }
        assertThat(result.candidates).hasSize(2)
        assertThat(result.confirm).isTrue()
    }

    @Test fun missingAuthorSubtitleAndKnownForeignLanguageRequireConfirmation() = runTest {
        for (edition in listOf(book(author = ""), book(title = request.title + ": Parte II"), book(language = "es"))) {
            val result = searchCatalogs(request, listOf(first), Locale.ITALIAN) { client { feed(edition) } }
            assertThat(result.candidates).hasSize(1)
            assertThat(result.confirm).isTrue()
        }
        val unknown = searchCatalogs(request.copy(author = null), listOf(first), Locale.ITALIAN) { client { feed(book()) } }
        assertThat(unknown.confirm).isTrue()
    }

    @Test fun doesNotDownloadAnUnrelatedTitleOrAuthorOrSearchUnconfiguredCatalogs() = runTest {
        val http = client { feed(book(author = "Other"), book(title = "Other")) }
        val catalogs = listOf(first, second.copy(catalog = null, needsLogin = true))
        val answer = searchCatalogs(request, catalogs, Locale.ITALIAN) {
            assertThat(it).isEqualTo(first)
            http
        }
        assertThat(answer).isEqualTo(SearchResult(emptyList()))
    }

    @Test fun failedSourceDoesNotDiscardOtherMatchesAndOutageIsDistinctFromAbsence() = runTest {
        val http = client {
            if (it.host == "one.example") throw IOException()
            feed(book(language = ""))
        }
        val partial = searchCatalogs(request, listOf(first, second), Locale.ITALIAN) { http }
        assertThat(partial.candidates.single().catalogId).isEqualTo(second.id)
        assertThat(partial.incomplete).isTrue()
        assertThat(partial.confirm).isFalse()
        val unavailable = searchCatalogs(request, listOf(first), Locale.ITALIAN) { http }
        assertThat(unavailable).isEqualTo(SearchResult(emptyList(), incomplete = true))
    }

    @Test fun doesNotForwardReadingTitlesToAnUnconfiguredSearchService() = runTest {
        val calls = mutableListOf<HttpUrl>()
        val http = client { url ->
            calls += url
            feed(link = search.replace("/find", "https://other.example/find"))
        }
        val answer = searchCatalogs(request, listOf(first), Locale.ITALIAN) { http }
        assertThat(calls.map { it.host }).containsExactly("one.example")
        assertThat(answer.candidates).isEmpty()
    }

    @Test fun ignoresStaleCatalogAfterFetchAndPropagatesCancellation() = runTest {
        var current = true
        val http = client { current = false; feed(book(), link = search) }
        val result = searchCatalogs(request, listOf(first), Locale.ITALIAN, current = { current }) { http }
        assertThat(result.candidates).isEmpty()
        val cancelled = runCatching {
            searchCatalogs(request, listOf(first), Locale.ITALIAN) { client { throw CancellationException() } }
        }
        assertThat(cancelled.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
    }
}
