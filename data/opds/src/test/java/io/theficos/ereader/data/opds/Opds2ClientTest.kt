package io.theficos.ereader.data.opds

import com.google.common.truth.Truth.assertThat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Opds2ClientTest {
    private val publication = """
      {"metadata":{"identifier":"urn:uuid:book-one","title":"One Book","author":[{"name":"Example Author"}],"language":["fr","en"],
        "description":"<p>A short book.</p>"},
       "links":[{"rel":["http://opds-spec.org/acquisition/open-access"],"type":"application/epub+zip","href":"one.epub"},
                {"rel":"alternate","type":"text/html","href":"one.html"}],
       "images":[{"type":"image/jpeg","href":"one.jpg"}]}
    """.trimIndent()
    private fun feed(publications: String = publication) = """
      {"metadata":{"title":"My books"},"publications":[$publications],
       "navigation":[{"title":"Authors","href":"authors"},{"title":"Newest","rel":"http://opds-spec.org/sort/new","href":"recent"}],
       "links":[{"rel":"search","type":"application/opds+json","href":"search{?query,unused}"},
                {"rel":"next","href":"?page=2"},{"rel":"previous","href":"?page=0"}],
       "facets":[{"metadata":{"title":"Language"},"links":[{"title":"Italian","href":"?lang=it","properties":{"activeFacet":true}}]}]}
    """.trimIndent()

    @Test fun `JSON feeds negotiate format and resolve all links against the final URL`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/shelf/"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/opds+json; charset=utf-8").setBody(feed()))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/opds+json").setBody(feed()))
            val client = OpdsClient(OkHttpClient())
            val answer = client.fetch(server.url("/start").toString())
            assertThat(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Accept")).contains("application/opds+json")
            assertThat(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).path).isEqualTo("/shelf/")
            val book = answer.publications.single()
            assertThat(answer.title).isEqualTo("My books")
            assertThat(book.title).isEqualTo("One Book")
            assertThat(book.author).isEqualTo("Example Author")
            assertThat(book.language).isEqualTo("fr")
            assertThat(book.entryId).isEqualTo("urn:uuid:book-one")
            assertThat(book.opdsDcId).isEqualTo("urn:uuid:book-one")
            assertThat(book.description).isEqualTo("A short book.")
            assertThat(book.epubDownloadHref).isEqualTo(server.url("/shelf/one.epub").toString())
            assertThat(book.coverUrl).isEqualTo(server.url("/shelf/one.jpg").toString())
            assertThat(book.webUrl).isEqualTo(server.url("/shelf/one.html").toString())
            assertThat(answer.navigation.first().href).isEqualTo(server.url("/shelf/authors").toString())
            assertThat(answer.latestHref).isEqualTo(server.url("/shelf/recent").toString())
            assertThat(answer.nextHref).isEqualTo(server.url("/shelf/?page=2").toString())
            assertThat(answer.previousHref).isEqualTo(server.url("/shelf/?page=0").toString())
            assertThat(answer.facets.single()).isEqualTo(OpdsFacet("Italian", server.url("/shelf/?lang=it").toString(), "Language", true))
            val search = client.resolveSearchUrl(answer.searchLink!!, "A & B")
            assertThat(search).isEqualTo(server.url("/shelf/search?query=A%20%26%20B").toString())
            assertThat(client.fetch(search).publications.single().title).isEqualTo("One Book")
            assertThat(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).path).isEqualTo("/shelf/search?query=A%20%26%20B")
        }
    }

    @Test fun `Atom and JSON publications expose the same reader model`() = runTest {
        MockWebServer().use { server ->
            server.start()
            val atom = """
              <feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/elements/1.1/">
                <title>My books</title><entry><id>urn:uuid:book-one</id><title>One Book</title>
                <author><name>Example Author</name></author><dc:identifier>urn:uuid:book-one</dc:identifier><dc:language>fr</dc:language>
                <summary>A short book.</summary>
                <link rel="http://opds-spec.org/acquisition/open-access" type="application/epub+zip" href="one.epub"/>
                <link rel="http://opds-spec.org/image" href="one.jpg"/>
                <link rel="alternate" type="text/html" href="one.html"/></entry>
              </feed>
            """.trimIndent()
            server.enqueue(MockResponse().setHeader("Content-Type", "application/atom+xml").setBody(atom))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/opds+json").setBody(feed()))
            val client = OpdsClient(OkHttpClient())
            val address = server.url("/shelf/").toString()
            assertThat(client.fetch(address).publications).isEqualTo(client.fetch(address).publications)
        }
    }

    @Test fun `JSON deduplicates downloads and ignores borrowing and non EPUB acquisition`() = runTest {
        MockWebServer().use { server ->
            server.start()
            val unsupported = """{"metadata":{"title":"Loan"},"links":[{"rel":"http://opds-spec.org/acquisition/borrow","type":"application/epub+zip","href":"loan.epub"}]}"""
            server.enqueue(MockResponse().setBody(feed("$publication,$unsupported,$publication")))
            val answer = OpdsClient(OkHttpClient()).fetch(server.url("/shelf/").toString())
            assertThat(answer.publications).hasSize(1)
            assertThat(answer.publications.single().title).isEqualTo("One Book")
        }
    }

    @Test fun `JSON groups single publications and descriptions use existing catalog model`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"metadata":{"title":{"en":"Grouped"}},"groups":[{"publications":[$publication],"navigation":[{"title":"More","href":"more"}]}]}"""))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/opds-publication+json").setBody(publication))
            val client = OpdsClient(OkHttpClient())
            val grouped = client.fetch(server.url("/shelf/").toString())
            assertThat(grouped.title).isEqualTo("Grouped")
            assertThat(grouped.navigation.single().href).isEqualTo(server.url("/shelf/more").toString())
            assertThat(client.fetch(server.url("/shelf/").toString()).publications).isEqualTo(grouped.publications)
        }
    }

    @Test fun `JSON OpenSearch descriptions keep description behavior and optional direct terms work`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"metadata":{"title":"Books"},"navigation":[],"links":[{"rel":"search","type":"application/opensearchdescription+xml","href":"search.xml"}]}"""))
            server.enqueue(MockResponse().setBody("""<OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/"><Url type="application/atom+xml" template="find?q={searchTerms}"/></OpenSearchDescription>"""))
            val client = OpdsClient(OkHttpClient())
            val answer = client.fetch(server.url("/shelf/").toString())
            assertThat(answer.searchLink!!.isDescription).isTrue()
            assertThat(client.resolveSearchUrl(answer.searchLink!!, "word")).isEqualTo(server.url("/shelf/find?q=word").toString())
            assertThat(client.resolveSearchUrl(OpdsSearchLink("find?q={searchTerms?}&lang={language?}", server.url("/shelf/").toString(), false), "word"))
                .isEqualTo(server.url("/shelf/find?q=word&lang=").toString())
        }
    }

    @Test fun `byte sniff handles whitespace and BOM without treating Atom as JSON`() = runTest {
        assertThat(looksLikeJsonObject(" \t\n<feed/>".toByteArray())).isFalse()
        assertThat(looksLikeJsonObject(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + "\n<feed/>".toByteArray())).isFalse()
        assertThat(looksLikeJsonObject(byteArrayOf())).isFalse()
        for (prefix in listOf(" \t\n", "\uFEFF\r\n ")) {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody(prefix + feed()))
                assertThat(OpdsClient(OkHttpClient()).fetch(server.url("/shelf/").toString()).publications.single().title)
                    .isEqualTo("One Book")
            }
        }
    }

    @Test fun `JSON books are recognised whatever the case of their type, and the others are counted`() {
        fun book(name: String, type: String) = """
            {"metadata":{"title":"$name","description":"<p>Tom &amp; Jerry &#8212; 1 < 2</p>"},
             "links":[{"rel":"http://opds-spec.org/acquisition","type":"$type","href":"$name"}]}"""
        val books = listOf(book("one", "Application/EPUB+ZIP; version=3"), book("two", "application/pdf"), book("three", "application/pdf"))
        val answer = parseOpds2(feed(books.joinToString()).encodeToByteArray(), "https://books.example/".toHttpUrl())
        assertThat(answer.publications.single().title).isEqualTo("one")
        assertThat(answer.publications.single().description).isEqualTo("Tom & Jerry \u2014 1 < 2")
        assertThat(answer.withoutEpub).isEqualTo(2)
    }
}
