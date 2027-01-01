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
import io.theficos.ereader.data.library.AffinityReasonDto
import io.theficos.ereader.data.library.AffinityResponse
import io.theficos.ereader.queue.QueueStore
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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

    private fun showReasons(vararg reasons: AffinityReasonDto) {
        compose.setContent {
            AffinityCard(AffinityResponse(1, score = 60, band = "moderate", reasons = reasons.toList(), generatedAt = ""))
        }
    }

    private fun reason(code: String?, args: String? = null, message: String = "From the server") =
        AffinityReasonDto("kind", "positive", message, code, args?.let(Json::parseToJsonElement))

    @Test @Config(qualifiers = "it") fun `affinity reasons are worded in the app's language`() {
        showReasons(
            reason("author_finished", """{"finished":1}"""),
            reason("author_abandoned", """{"abandoned":2}"""),
            reason("theme_finish", """{"theme":"science fiction","finished":3,"abandoned":1}"""),
            reason("theme_abandoned", """{"theme":"tides","abandoned":2,"total":3}"""),
            reason("series_continues", "{}"),
            reason("series_abandoned", "{}"),
            reason("series_in_library"),
            reason("language_match", """{"language":"en"}"""),
            reason("language_mismatch", """{"language":"de"}"""),
        )
        listOf(
            "Hai finito 1 libro di questo autore.",
            "Hai abbandonato 2 libri di questo autore.",
            "Corrisponde a un tema che porti spesso a termine, «Fantascienza» (3 completati, 1 abbandonato).",
            "Hai abbandonato 2 libri su 3 con l’etichetta «Tides».",
            "Continua una serie che stai leggendo.",
            "Hai abbandonato questa serie.",
            "Corrisponde a una serie della tua biblioteca.",
            "Corrisponde alla lingua in cui leggi di più, inglese.",
            "Leggi soprattutto in tedesco.",
        ).forEach { compose.onNodeWithText("+ $it").assertExists() }
        compose.onNodeWithText("From the server", substring = true).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "it") fun `a reason the app cannot word shows the server's sentence`() {
        val unusable = listOf(
            reason(null), // an older server
            reason("a_later_code", """{"finished":1}"""),
            reason("author_finished"),
            reason("author_finished", "null"),
            reason("author_finished", "[1]"),
            reason("author_finished", """{"finished":"2"}"""),
            reason("author_finished", """{"finished":1.5}"""),
            reason("author_abandoned", """{"abandoned":{}}"""),
            reason("theme_finish", """{"theme":7,"finished":3,"abandoned":0}"""),
            reason("theme_abandoned", """{"theme":"tides","abandoned":2}"""),
            reason("language_match", """{"language":""}"""),
            reason("language_mismatch", """{"language":"not a language"}"""),
        ).mapIndexed { index, reason -> reason.copy(message = "Sentence $index.") }
        showReasons(*unusable.toTypedArray())
        unusable.forEach { compose.onNodeWithText("+ ${it.message}").assertExists() }
    }

    @Test fun `a missing cover is asked for as missing, not as a blank image`() {
        assertThat(openLibraryCover("9780306406157"))
            .isEqualTo("https://covers.openlibrary.org/b/isbn/9780306406157-L.jpg?default=false")
    }
}
