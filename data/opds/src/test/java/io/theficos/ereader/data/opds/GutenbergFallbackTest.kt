package io.theficos.ereader.data.opds

import com.google.common.truth.Truth.assertThat
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
}
