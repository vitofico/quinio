package io.theficos.ereader.ui.hosted

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.library.hosted.HostedBooksClient
import io.theficos.ereader.data.library.hosted.HostedBooksRepository
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class HostedBooksScreenComposeTest {
    // The default dispatcher would let an answer change the page from its network thread.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val compose = createComposeRule(StandardTestDispatcher())

    private val hash = "a".repeat(32)
    private var downloads = 0
    private val opened = mutableListOf<Long>()

    private fun show(page: String, onDevice: Map<String, Long> = emptyMap()) {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            val body = when {
                path.endsWith("capabilities") -> """{"max_file_bytes":100,"allowance_bytes":10737418240,"used_bytes":900000}"""
                path.endsWith("content") -> "wrong bytes".also { downloads++ }
                else -> page
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val repository = HostedBooksRepository(
            HostedBooksClient("https://books.example", http), File(System.getProperty("java.io.tmpdir")!!),
            { true }, { null }, { false }, { "" }, { 0L }, {},
        )
        compose.setContent {
            HostedBooksScreen(repository, titleFor = { null }, onDevice = onDevice, onOpen = { opened += it })
        }
    }

    private fun await(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun book(id: String, title: String, hash: String) =
        """{"id":"$id","content_hash":"$hash","bytes":3,"sha256":"${"b".repeat(64)}","state":"ready","title":"$title"}"""

    @Test fun `little used space does not read as none`() {
        show("""{"books":[],"next_cursor":null}""")
        await("Server storage: 900 kB of 11 GB used")
        // The books arrive in an answer of their own.
        await("No hosted EPUBs are ready yet.")
    }

    @Test fun `a page without ready books is not the end of the list`() {
        show("""{"books":[],"next_cursor":"next"}""")
        await("More books")
        compose.onNodeWithText("No hosted EPUBs are ready yet.").assertDoesNotExist()
    }

    @Test fun `a failed download is told in the row of its own book`() {
        show("""{"books":[${book("one", "Villette", hash)},${book("two", "Shirley", "c".repeat(32))}]}""")
        await("Villette")
        compose.onAllNodesWithText("Keep on device")[0].performClick()
        await("Retry")
        val problem = compose.onNodeWithText("Could not keep this book", substring = true).getUnclippedBoundsInRoot()
        assertThat(problem.top).isAtLeast(compose.onNodeWithText("Villette").getUnclippedBoundsInRoot().bottom)
        assertThat(problem.bottom).isAtMost(compose.onNodeWithText("Shirley").getUnclippedBoundsInRoot().top)
        compose.onAllNodesWithText("Keep on device").assertCountEquals(1)
        compose.onNodeWithText("Retry").performClick()
        compose.waitUntil(10_000) { downloads == 2 }
    }

    @Test fun `a book already here opens even when the server cannot give its position`() {
        show("""{"books":[${book("one", "Villette", hash)}]}""", onDevice = mapOf(hash to 7L))
        await("On this device")
        compose.onNodeWithText("Keep on device").assertDoesNotExist()
        compose.onNodeWithText("Open").performClick()
        compose.waitUntil(10_000) { opened == listOf(7L) }
        compose.onNodeWithText("Could not keep this book", substring = true).assertDoesNotExist()
    }
}
