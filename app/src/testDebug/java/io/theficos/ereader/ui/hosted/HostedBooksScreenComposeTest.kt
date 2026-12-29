package io.theficos.ereader.ui.hosted

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import io.theficos.ereader.data.library.hosted.HostedBooksClient
import io.theficos.ereader.data.library.hosted.HostedBooksRepository
import java.io.File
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
    @get:Rule val compose = createComposeRule()

    @Test fun `little used space does not read as none`() {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val body = if (chain.request().url.encodedPath.endsWith("capabilities")) {
                """{"max_file_bytes":100,"allowance_bytes":10737418240,"used_bytes":900000}"""
            } else """{"books":[],"next_cursor":null}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val repository = HostedBooksRepository(
            HostedBooksClient("https://books.example", http), File("unused"), { true }, { null }, { false }, { "" }, { 0L }, {},
        )
        compose.setContent { HostedBooksScreen(repository, titleFor = { null }, onOpen = {}) }

        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("Server storage: 900 kB of 11 GB used")).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
