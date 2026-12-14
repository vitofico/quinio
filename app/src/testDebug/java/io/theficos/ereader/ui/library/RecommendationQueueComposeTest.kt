package io.theficos.ereader.ui.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.ai.AuthorInsight
import io.theficos.ereader.data.ai.BookInsightPayload
import io.theficos.ereader.data.ai.ComparativeAnchor
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.QueueSource
import io.theficos.ereader.ui.bookdetail.InsightOrigin
import io.theficos.ereader.ui.bookdetail.InsightSection
import io.theficos.ereader.ui.bookdetail.InsightUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class RecommendationQueueComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun queuedCardOpensQueueInsteadOfAddingAgain() {
        var items by mutableStateOf(emptyList<QueueItem>())
        var opened = 0
        val rec = Recommendation("The Sea", "A. Writer", QueueSource.INSIGHTS, "From your profile", null)
        compose.setContent {
            RecommendationQueueButton(
                rec,
                RecommendationQueue(emptyList(), items, { items += it.toQueueItem() }, { opened++ }),
            )
        }
        compose.onNodeWithText("Add to reading queue").performClick()
        compose.onNodeWithContentDescription("The Sea is in the reading queue. Open queue").performClick()
        compose.runOnIdle {
            assertThat(items.single().rationale).isEqualTo(rec.rationale)
            assertThat(opened).isEqualTo(1)
        }
    }

    @Test fun insightsKeepTheSourceBookSeparateFromTheSuggestedEdition() {
        val added = mutableListOf<QueueItem>()
        val queue = RecommendationQueue(emptyList(), emptyList(), { added += it.toQueueItem() }, {})
        val origin = InsightOrigin(queue, "First volume", "A. Writer", "a".repeat(64))
        val payload = BookInsightPayload(
            author = AuthorInsight(notableWorks = listOf("First volume", "Second volume")),
            comparativeAnchors = listOf(ComparativeAnchor("Another book", "B. Writer", "Narrative style")),
        )
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                InsightSection(InsightUiState.Loaded(payload, emptyList()), onRetry = {}, origin = origin)
            }
        }
        compose.onNodeWithContentDescription("Add First volume to reading queue").assertDoesNotExist()
        for (title in listOf("Second volume", "Another book")) {
            compose.onNodeWithContentDescription("Add $title to reading queue").performScrollTo().performClick()
        }
        compose.runOnIdle {
            assertThat(added.map { it.author }).containsExactly("A. Writer", "B. Writer").inOrder()
            assertThat(added.last().rationale).contains("Narrative style")
            for (item in added) {
                assertThat(item.hash).isNull()
                assertThat(item.source).isEqualTo(QueueSource.BOOK_INSIGHTS)
                assertThat(item.sourceHash).isEqualTo(origin.hash)
                assertThat(item.rationale).contains(origin.title)
            }
        }
    }
}
