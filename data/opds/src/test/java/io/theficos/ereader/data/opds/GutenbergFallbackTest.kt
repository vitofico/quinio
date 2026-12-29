package io.theficos.ereader.data.opds

import com.google.common.truth.Truth.assertThat
import java.net.HttpURLConnection
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GutenbergFallbackTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `504 uses the cached Gutenberg index for language search and pagination only`() = runTest {
        val os = folder.newFile()
        os.writeText(buildString {
            appendLine("Text#,Type,Issued,Title,Language,Authors")
            appendLine("1,Text,2024-01-01,English only,en,Dante")
            appendLine("2,Sound,2024-01-01,Italian audio,it,Dante")
            appendLine("31,Text,2024-01-01,Citta del viandante,it,Other")
            for (id in 3..30) appendLine("$id,Text,2024-01-01,\"Città, libro $id\",it;la,\"Dante, Alighieri\"")
        })
        val requests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(HttpURLConnection.HTTP_GATEWAY_TIMEOUT).message("Timeout").body("".toResponseBody()).build()
        }.build()
        val client = OpdsClient(http, gutenbergFallback = GutenbergFallback(os))
        val filtered = client.fetch("https://www.gutenberg.org/ebooks/search.opds/?query=l.it+citta+dante")
        assertThat(filtered.publications).hasSize(25)
        assertThat(filtered.publications.first().language).isEqualTo("it")
        assertThat(filtered.publications.first().title).isEqualTo("Città, libro 30")
        assertThat(filtered.publications.first().epubDownloadHref)
            .isEqualTo("https://gutenberg.pglaf.org/cache/epub/30/pg30-images-3.epub")
        val second = client.fetch(checkNotNull(filtered.nextHref))
        assertThat(second.publications.map { it.title }).containsExactly("Città, libro 5", "Città, libro 4", "Città, libro 3")
        assertThat(second.previousHref).contains("query=l.it")
        assertThat(second.nextHref).isNull()
        assertThat(requests.get()).isEqualTo(1)
        assertThat(client.fetch("https://www.gutenberg.org/ebooks/3.opds").publications.single().title)
            .isEqualTo("Città, libro 3")
        val failure = runCatching { client.fetch("https://another.example/ebooks.opds/") }.exceptionOrNull()
        assertThat((failure as OpdsHttpException).code).isEqualTo(504)
    }

    @Test fun `mirror alternatives use only exact public Gutenberg file paths`() {
        val valid = "https://gutenberg.pglaf.org/cache/epub/42/pg42-images-3.epub"
        assertThat(gutenbergMirrorAlternatives(valid).first())
            .isEqualTo("https://mirror.cs.odu.edu/gutenberg-epub/42/pg42-images-3.epub")
        assertThat(gutenbergMirrorAlternatives(valid.replace("pg42", "pg43"))).isEmpty()
        assertThat(gutenbergMirrorAlternatives(valid.replace("pglaf.org", "example.com"))).isEmpty()
    }

    private val latest = "https://www.gutenberg.org/ebooks/search.opds/".toHttpUrl()
    private fun csv(title: String, books: Int) = buildString {
        appendLine("Text#,Type,Issued,Title,Language,Authors")
        for (id in 1..books) appendLine("$id,Text,2024-01-01,$title,en,Author")
    }

    @Test fun `a list given back to memory is read from the device again`() {
        val file = folder.newFile().apply { writeText(csv("First", 1)) }
        val http = OkHttpClient.Builder().addInterceptor { error("No request expected") }.build()
        val fallback = GutenbergFallback(file, http)
        fun title() = fallback.feed(latest)?.publications?.single()?.title
        assertThat(title()).isEqualTo("First")
        file.writeText(csv("Second", 1))
        assertThat(title()).isEqualTo("First")
        fallback.snapshot.clear()
        assertThat(title()).isEqualTo("Second")
    }

    @Test fun `a slow list that keeps moving arrives, and mirrors that stall share one limit`() {
        MockWebServer().use { server ->
            server.start()
            val asked = CopyOnWriteArrayList<String>()
            val http = OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).addInterceptor { chain ->
                asked += chain.request().url.host
                chain.proceed(chain.request().newBuilder().url(server.url("/pg_catalog.csv")).build())
            }.build()
            val body = csv("Slow", 10_000)
            // Longer in all than the time one read may take.
            server.enqueue(MockResponse().setBody(body).throttleBody(body.length / 6L, 300, TimeUnit.MILLISECONDS))
            assertThat(GutenbergFallback(folder.root.resolve("slow.csv"), http).canBrowse(latest)).isTrue()
            assertThat(asked).hasSize(1)

            repeat(3) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
            asked.clear()
            val stalled = GutenbergFallback(folder.root.resolve("stalled.csv"), http, refreshLimitMillis = 1_500)
            assertThat(stalled.canBrowse(latest)).isFalse()
            assertThat(asked).hasSize(2)
        }
    }
}
