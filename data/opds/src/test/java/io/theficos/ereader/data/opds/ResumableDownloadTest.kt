package io.theficos.ereader.data.opds

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class ResumableDownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private fun nextRequest() = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "No download request within 5 seconds" }
    private val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
    private val downloader get() = BookDownloader(http, tmp.root)
    private val url get() = server.url("/download?private=example").toString()
    private val name = "queue-item.epub"
    private val part get() = File(tmp.root, "$name.part")
    private val metadata get() = File(tmp.root, "$name.part.meta")
    private val payload = "0123456789abcdef".repeat(1024)
    private val tag = "\"v1\""

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    // A real socket interruption followed by a fresh downloader models a worker restart.
    private suspend fun interrupt(response: MockResponse = MockResponse().setHeader("ETag", tag)) {
        server.enqueue(response.setBody(payload).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        val failure = runCatching { downloader.downloadResumable(url, name) { _, _ -> } }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(File(tmp.root, name).exists()).isFalse()
        assertThat(nextRequest().getHeader("Range")).isNull()
    }

    private fun remaining(start: Int) = MockResponse().setResponseCode(206)
        .setHeader("Content-Range", "bytes $start-${payload.lastIndex}/${payload.length}")
        .setHeader("ETag", tag)
        .setBody(payload.substring(start))

    @Test fun `retry requests only the missing bytes and reports cumulative progress`() = runTest {
        interrupt()
        val offset = part.length().toInt()
        assertThat(offset).isGreaterThan(0)
        assertThat(metadata.readText()).doesNotContain("private")
        server.enqueue(remaining(offset))
        val progress = mutableListOf<Long>()
        val file = downloader.downloadResumable(url, name) { sent, total ->
            progress += sent
            assertThat(total).isEqualTo(payload.length.toLong())
        }
        val retry = nextRequest()
        assertThat(retry.getHeader("Range")).isEqualTo("bytes=$offset-")
        assertThat(retry.getHeader("If-Range")).isEqualTo(tag)
        assertThat(retry.getHeader("Accept-Encoding")).isEqualTo("identity")
        assertThat(progress.first()).isGreaterThan(offset.toLong())
        assertThat(progress.last()).isEqualTo(payload.length.toLong())
        assertThat(file.readText()).isEqualTo(payload)
        assertThat(tmp.root.listFiles()!!.toList()).containsExactly(file)
    }

    @Test fun `old enough Last-Modified is usable without an ETag`() = runTest {
        val modified = "Sun, 06 Nov 1994 08:49:37 GMT"
        interrupt(MockResponse().setHeader("Last-Modified", modified).setHeader("Date", "Sun, 06 Nov 1994 08:52:00 GMT"))
        server.enqueue(remaining(part.length().toInt()).removeHeader("ETag").setHeader("Last-Modified", modified))
        assertThat(downloader.downloadResumable(url, name) { _, _ -> }.readText()).isEqualTo(payload)
        assertThat(nextRequest().getHeader("If-Range")).isEqualTo(modified)
    }

    @Test fun `full response replaces stale bytes even if the server ignores Range`() = runTest {
        interrupt()
        server.enqueue(MockResponse().setHeader("ETag", "\"v2\"").setBody("new"))
        assertThat(downloader.downloadResumable(url, name) { _, _ -> }.readText()).isEqualTo("new")
        assertThat(nextRequest().getHeader("If-Range")).isEqualTo(tag)
    }

    @Test fun `bad offset changed validator or refused range triggers one fresh download`() = runTest {
        for (case in 0..2) {
            interrupt()
            val offset = part.length().toInt()
            server.enqueue(when (case) {
                0 -> remaining(offset - 1)
                1 -> remaining(offset).setHeader("ETag", "\"v2\"")
                else -> MockResponse().setResponseCode(416)
            })
            server.enqueue(MockResponse().setBody("new"))
            assertThat(downloader.downloadResumable(url, name) { _, _ -> }.readText()).isEqualTo("new")
            assertThat(nextRequest().getHeader("If-Range")).isEqualTo(tag)
            assertThat(nextRequest().getHeader("Range")).isNull()
            File(tmp.root, name).delete()
        }
    }

    @Test fun `weak validators are not retained and changed URLs never reuse bytes`() = runTest {
        interrupt(MockResponse().setHeader("ETag", "W/$tag"))
        assertThat(tmp.root.listFiles()!!.toList()).isEmpty()
        interrupt()
        server.enqueue(MockResponse().setBody("other"))
        val other = server.url("/different").toString()
        assertThat(downloader.downloadResumable(other, name) { _, _ -> }.readText()).isEqualTo("other")
        assertThat(nextRequest().getHeader("Range")).isNull()
    }

    @Test fun `HTTP error preserves prior partial until explicit discard`() = runTest {
        interrupt()
        val before = part.readBytes()
        server.enqueue(MockResponse().setResponseCode(503))
        val failure = runCatching { downloader.downloadResumable(url, name) { _, _ -> } }.exceptionOrNull()
        assertThat((failure as BookDownloadException).statusCode).isEqualTo(503)
        assertThat(part.readBytes()).isEqualTo(before)
        downloader.discardPartial(name)
        assertThat(tmp.root.listFiles()!!.toList()).isEmpty()
    }

    @Test fun `cancellation interrupts blocked HTTP and retains valid resume point`() = runBlocking {
        interrupt()
        val before = part.readBytes()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val transfer = launch(Dispatchers.IO) { downloader.downloadResumable(url, name) { _, _ -> } }
        assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull()
        withTimeout(3_000) { transfer.cancelAndJoin() }
        assertThat(part.readBytes()).isEqualTo(before)
    }
}
