package io.theficos.ereader.ui.library

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.ui.UiText
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.queue.QueueSource
import io.theficos.ereader.taste.TastePick
import io.theficos.ereader.ui.englishContext
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Smoke tests for the Compose UI test harness. The point is to prove that
 * `scripts/dgradle :app:testDebugUnitTest` can render Material 3 composables
 * under Robolectric and query the resulting semantics tree — not to lock in
 * every pixel of these screens.
 *
 * Robolectric is required even with `createComposeRule()` because Compose's
 * test rule indirectly touches Android framework classes (Looper,
 * Choreographer, etc.) that a plain JVM JUnit run can't satisfy. SDK 33
 * matches the rest of the app's Robolectric-running tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class LibraryScreensComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun libraryInsights_disabled_aiOff_rendersOptInCopyAndSettingsCta() {
        composeRule.setContent {
            LibraryInsightsScreenContent(
                state = LibraryInsightsUiState.Disabled.AiOff,
                onShowDetails = {},
                onOpenBook = {},
                onOpenWeb = {},
                onOpenSettings = {},
                onRefresh = {},
            )
        }

        composeRule
            .onNodeWithText(LibraryInsightsUiState.Disabled.AiOff.message.asString(englishContext()))
            .assertIsDisplayed()
        composeRule.onNodeWithText("Open AI settings").assertIsDisplayed()
        composeRule.onNodeWithText("Library insights").assertIsDisplayed()
    }

    @Test fun localRecommendationsOpenAndQueueWhileServerIsOffline() {
        val book = Document(
            id = 12L, identity = DocumentIdentity(contentHash = "book"), title = "The Garden",
            author = "A. Writer", downloadUrl = "", localPath = "", coverPath = null, downloadedAt = 0L,
        )
        val basedOn = book.copy(id = 3L, title = "The River", identity = DocumentIdentity(contentHash = "source"))
        var opened: Long? = null
        var queued: Recommendation? = null
        composeRule.setContent {
            LibraryInsightsScreenContent(
                queue = RecommendationQueue(listOf(book, basedOn), emptyList(), { queued = it }, {}),
                picks = listOf(TastePick(book, basedOn, sameAuthor = true)),
                state = LibraryInsightsUiState.Error.Network(UiText.Dynamic("Offline")),
                onShowDetails = { opened = it },
                onOpenBook = {},
                onOpenWeb = {},
                onOpenSettings = {},
                onRefresh = { error("Local action must not generate an AI profile") },
            )
        }
        composeRule.onNodeWithText("The Garden").performClick()
        composeRule.onNodeWithContentDescription("Add The Garden to reading queue").performClick()
        composeRule.runOnIdle {
            assertThat(opened).isEqualTo(book.id)
            assertThat(queued?.local).isEqualTo(book)
            assertThat(queued?.source).isEqualTo(QueueSource.BOOK_INSIGHTS)
            assertThat(queued?.sourceHash).isEqualTo("source")
            assertThat(queued?.rationale).isEqualTo("Same author as The River")
        }
    }
}
