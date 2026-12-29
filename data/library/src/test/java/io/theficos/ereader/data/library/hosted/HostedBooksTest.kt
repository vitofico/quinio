package io.theficos.ereader.data.library.hosted

import com.google.common.truth.Truth.assertThat
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HostedBooksTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val bytes = "fixture EPUB bytes".toByteArray()
    private val checksum = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val book get() = HostedBook("one", "fixture-hash", 1, bytes.size.toLong(), checksum, "ready")
    @Before fun start() { server = MockWebServer(); server.start() }
    @After fun stop() { server.shutdown() }
    private fun client() = HostedBooksClient(server.url("/").toString(), OkHttpClient())

    @Test fun downloadsOnceVerifiesThenRestoresProgressOnEachOpen() = runTest {
        server.enqueue(MockResponse().setBody(String(bytes)))
        var saved: Long? = null
        var imports = 0
        var restores = 0
        val parts = temporary.newFolder()
        val repository = HostedBooksRepository(client(), parts, { true }, { saved }, { true }, { "fixture-hash" },
            { imports++; saved = 17L; 17L }, { restores++ })
        assertThat(repository.keep(book)).isEqualTo(17L)
        assertThat(repository.keep(book)).isEqualTo(17L)
        assertThat(imports).isEqualTo(1)
        assertThat(restores).isEqualTo(2)
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(parts.listFiles()).isEmpty()
    }

    @Test fun aBookWhoseFileIsGoneIsDownloadedAgain() = runTest {
        server.enqueue(MockResponse().setBody(String(bytes)))
        var present = false
        val repository = HostedBooksRepository(client(), temporary.newFolder(), { true }, { 17L }, { present },
            { "fixture-hash" }, { present = true; 17L }, {})
        assertThat(repository.keep(book)).isEqualTo(17L)
        assertThat(present).isTrue()
        assertThat(repository.keep(book)).isEqualTo(17L)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test fun refusesChecksumOrEditionMismatchAndRemovesTemporaryFile() = runTest {
        for (invalidChecksum in listOf(true, false)) {
            server.enqueue(MockResponse().setBody(if (invalidChecksum) "bad" else String(bytes)))
            val parts = temporary.newFolder()
            var imports = 0
            val repository = HostedBooksRepository(client(), parts, { true }, { null }, { true }, { "different-edition" },
                { imports++; 1L }, {})
            assertThat(runCatching { repository.keep(book) }.isFailure).isTrue()
            assertThat(imports).isEqualTo(0)
            assertThat(parts.listFiles()).isEmpty()
        }
    }

    @Test fun staleAccountCannotStartDownload() = runTest {
        val repository = HostedBooksRepository(client(), temporary.newFolder(), { false }, { null }, { true },
            { "fixture-hash" }, { 1L }, {})
        assertThat(runCatching { repository.keep(book) }.isFailure).isTrue()
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test fun capabilitiesAndPaginationUseAccountBooksRoutes() = runTest {
        server.enqueue(MockResponse().setBody("""{"max_file_bytes":100,"allowance_bytes":200,"used_bytes":40}"""))
        server.enqueue(MockResponse().setBody("""{"books":[],"next_cursor":"next"}"""))
        val client = client()
        assertThat(client.capabilities().usedBytes).isEqualTo(40)
        assertThat(client.page("cursor").nextCursor).isEqualTo("next")
        assertThat(checkNotNull(server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS)).path).isEqualTo("/books/v1/capabilities")
        val page = checkNotNull(server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS))
        assertThat(page.requestUrl?.queryParameter("cursor")).isEqualTo("cursor")
        assertThat(page.requestUrl?.queryParameter("limit")).isEqualTo("100")
    }
}
