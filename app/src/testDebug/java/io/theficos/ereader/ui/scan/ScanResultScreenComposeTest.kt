package io.theficos.ereader.ui.scan

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.metadata.MetadataBundle
import io.theficos.ereader.data.ai.AiClient
import io.theficos.ereader.data.ai.AiRepository
import io.theficos.ereader.data.ai.FakeInsightDao
import io.theficos.ereader.queue.QueueStore
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
class ScanResultScreenComposeTest {
    @get:Rule val compose = createComposeRule()

    private val off = "AI isn’t available for your account right now. Check AI features in Settings."
    private var enabled = false

    @Test fun `the insight button follows the server's answer and says when AI is off`() {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val body = if (chain.request().url.encodedPath.endsWith("config")) """{"configured":true,"model_id":"m"}"""
                else """{"ai_enabled":$enabled}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val ai = AiRepository(AiClient({ "https://books.example" }, http, language = { "en" }), FakeInsightDao(), appLanguage = { "en" })
        val viewModel = ScanResultViewModel(ScanResultData("", MetadataBundle("Villette", "Charlotte Brontë"), null, false), ai)
        try {
            compose.setContent {
                ScanResultScreen(
                    QueueStore(ApplicationProvider.getApplicationContext<Context>(), "scan"),
                    onOpenQueue = {}, viewModel = viewModel, onBack = {},
                )
            }
            // Not known yet: the screen makes no claim.
            compose.onNodeWithText("Get full insight").assertIsNotEnabled()
            compose.onNodeWithText(off).assertDoesNotExist()

            runBlocking { ai.refresh() }
            compose.onNodeWithText(off).assertExists()
            compose.onNodeWithText("Get full insight").assertIsNotEnabled()

            enabled = true
            runBlocking { ai.refresh() }
            compose.onNodeWithText(off).assertDoesNotExist()
            compose.onNodeWithText("Get full insight").assertIsEnabled()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test fun `a missing cover is asked for as missing, not as a blank image`() {
        assertThat(openLibraryCover("9780306406157"))
            .isEqualTo("https://covers.openlibrary.org/b/isbn/9780306406157-L.jpg?default=false")
    }
}
