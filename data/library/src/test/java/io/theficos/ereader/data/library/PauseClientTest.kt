package io.theficos.ereader.data.library

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test

class PauseClientTest {
    @Test fun `pause update names its expected revision and sends a real null tombstone`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"revision":4,"bookmark":null}"""))
            val client = PauseClient(server.url("/").toString(), OkHttpClient())
            assertThat(client.put("edition", 3, null)).isEqualTo(SharedPauseState(4, null))
            val request = checkNotNull(server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS))
            assertThat(request.path).isEqualTo("/library/v1/pause/edition")
            assertThat(request.method).isEqualTo("PUT")
            assertThat(request.body.readUtf8()).isEqualTo("""{"expected_revision":3,"bookmark":null}""")
        } finally { server.shutdown() }
    }

    @Test fun `conflicts retain the current remote copy without retrying a blind overwrite`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"detail":"pause_conflict","current":{"revision":8,"bookmark":{"locator":"there","note":"Remote","passage":"Quote"}}}"""))
            val client = PauseClient(server.url("/").toString(), OkHttpClient())
            val failure = runCatching { client.put("edition", 2, null) }.exceptionOrNull() as PauseConflict
            assertThat(failure.current.revision).isEqualTo(8)
            assertThat(failure.current.bookmark?.note).isEqualTo("Remote")
            assertThat(server.requestCount).isEqualTo(1)
        } finally { server.shutdown() }
    }
}
