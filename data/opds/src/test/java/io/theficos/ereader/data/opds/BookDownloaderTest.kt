package io.theficos.ereader.data.opds

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.TimeUnit

class BookDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private lateinit var downloader: BookDownloader

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        downloader = BookDownloader(OkHttpClient(), tmp.root)
    }

    @After fun tearDown() { server.shutdown() }

    @Test fun `a download nobody resumes keeps the whole book or nothing`() = runBlocking {
        val payload = ByteArray(8 * 1024) { (it % 251).toByte() }
        val url = server.url("/opds/download/42/epub").toString()
        fun book() = MockResponse().setHeader("ETag", "\"v1\"").setBody(Buffer().write(payload))
        server.enqueue(book())
        val file = downloader.downloadOnce(url)
        assertThat(file.readBytes()).isEqualTo(payload)
        assertThat(file.delete()).isTrue()

        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(book().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        repeat(2) {
            assertThat(runCatching { downloader.downloadOnce(url) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
            assertThat(tmp.root.list()).isEmpty()
        }

        server.enqueue(book().throttleBody(1024, 1, TimeUnit.SECONDS))
        val transfer = launch(Dispatchers.IO) { downloader.downloadOnce(url) }
        withTimeout(5_000) { while (tmp.root.list().isNullOrEmpty()) delay(10) }
        withTimeout(3_000) { transfer.cancelAndJoin() }
        assertThat(tmp.root.list()).isEmpty()
    }

    @Test fun `downloadCover writes bytes to the books dir`() = runTest {
        val coverBytes = ByteArray(1024) { (it % 251).toByte() }
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "image/jpeg")
                .setBody(Buffer().write(coverBytes))
        )
        val out = downloader.downloadCover(
            server.url("/cover.jpg").toString(),
            "abc.jpg",
        )
        assertThat(out).isNotNull()
        assertThat(out!!.exists()).isTrue()
        assertThat(out.readBytes()).isEqualTo(coverBytes)
    }

    @Test fun `downloadCover returns null on http error`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        val out = downloader.downloadCover(
            server.url("/cover.jpg").toString(),
            "missing.jpg",
        )
        assertThat(out).isNull()
    }
}
