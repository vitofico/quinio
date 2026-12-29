package io.theficos.ereader.ui.catalogdetail

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import io.theficos.ereader.core.metadata.MetadataBundle
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.ai.AiConfig
import io.theficos.ereader.data.ai.AiPreferences
import io.theficos.ereader.data.ai.AiStyle
import io.theficos.ereader.data.ai.BookInsightPayload
import io.theficos.ereader.data.ai.BookInsightResponse
import io.theficos.ereader.data.opds.OpdsPublication
import io.theficos.ereader.queue.QueueStore
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "de")
class CatalogDetailScreenComposeTest {
    @get:Rule val compose = createComposeRule()

    private val ai = object : CatalogAiPort {
        override val configFlow = MutableStateFlow<AiConfig?>(AiConfig(configured = true))
        override val prefsFlow = MutableStateFlow<AiPreferences?>(AiPreferences(aiEnabled = true, style = AiStyle()))
        override suspend fun getCachedInsight(identity: DocumentIdentity) = BookInsightResponse(
            payload = BookInsightPayload(intro = "Ein Buch."), sources = emptyList(),
            modelId = "m", promptVersion = "1", generatedAt = "2026-05-17T00:00:00Z",
        )
        override suspend fun lookupInsight(identity: DocumentIdentity, bundle: MetadataBundle) = error("it is cached")
    }

    private fun viewModel(calibreId: String?) = CatalogDetailViewModel(
        OpdsPublication(
            title = "Buch", author = null, epubDownloadHref = "https://books.example/1.epub", coverUrl = null,
            webUrl = "https://books.example/1", calibreBookId = calibreId,
        ),
        ai,
    )

    @Test fun `the page speaks the app's language and names calibre-web only for its books`() {
        val queue = QueueStore(ApplicationProvider.getApplicationContext<Context>(), "detail-test")
        var shown by mutableStateOf(viewModel(calibreId = null))
        compose.setContent {
            CatalogDetailScreen(queueStore = queue, onOpenQueue = {}, viewModel = shown, onBack = {}, coverScope = null)
        }
        compose.onNodeWithText("KI-EINBLICKE").assertExists()
        compose.onNodeWithText("Auf der Website des Katalogs öffnen").assertExists()

        shown = viewModel(calibreId = "42")

        compose.onNodeWithText("In calibre-web öffnen").assertExists()
    }
}
