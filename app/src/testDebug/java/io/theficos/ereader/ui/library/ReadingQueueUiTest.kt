package io.theficos.ereader.ui.library

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.queue.QueueEdition
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.QueueState
import io.theficos.ereader.queue.QueueStatus
import io.theficos.ereader.queue.QueueStore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class ReadingQueueUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun ambiguousChoiceQueuesOnlyTheSelectedEdition() {
        val store = QueueStore(ApplicationProvider.getApplicationContext<Context>(), "editions")
        val first = QueueEdition("id", "Local", "The Book", null, "https://example.org/a", catalogKey = "k")
        val second = first.copy(title = "The Book (Illustrated)", url = "https://example.org/b")
        store.add(QueueItem("The Book", status = QueueStatus.CHOOSE, candidates = listOf(first, second)))
        compose.setContent {
            val state = store.state.collectAsState().value
            ReadingQueueRow(
                item = state.items.single(), state = state, store = store, book = null, result = null,
                onOpen = {}, onSearchCatalog = {}, onImport = {}, onInsights = {}, onFirst = {},
            )
        }
        compose.onNodeWithText("Choose an edition").assertIsDisplayed()
        compose.onNodeWithText(second.title).performClick()
        compose.runOnIdle {
            val queued = store.state.value.items.single()
            assertThat(queued.edition).isEqualTo(second)
            assertThat(queued.status).isEqualTo(QueueStatus.PENDING)
        }
    }

    @Test fun catalogSelectorShowsProgressAndOpensTheQueueWithoutOpds() {
        val state = QueueState(items = listOf(QueueItem("The Book", status = QueueStatus.DOWNLOADING, progress = 42)))
        var opened = false
        compose.setContent {
            io.theficos.ereader.ui.catalog.CatalogSelector(
                source = io.theficos.ereader.ui.catalog.CatalogSource.OPDS,
                catalogs = emptyList(), activeId = null, queue = state, hasHosted = false,
            ) { source, _ -> opened = source == io.theficos.ereader.ui.catalog.CatalogSource.QUEUE }
        }
        compose.onNodeWithText("Downloading · 42%").assertIsDisplayed()
        compose.onNodeWithText("OPDS catalogs").performClick()
        compose.onNodeWithText("Books on your server").assertDoesNotExist()
        compose.onNodeWithText("Reading queue · 1").performClick()
        compose.runOnIdle { assertThat(opened).isTrue() }
    }

    @Test fun unavailableBookCanBeFoundManuallyOrRetried() {
        val store = QueueStore(ApplicationProvider.getApplicationContext<Context>(), "unavailable")
        store.add(QueueItem("The Book", status = QueueStatus.UNAVAILABLE))
        var search = ""
        var importing = false
        compose.setContent {
            val state = store.state.collectAsState().value
            ReadingQueueRow(
                item = state.items.single(), state = state, store = store, book = null, result = null,
                onOpen = {}, onSearchCatalog = { search = it }, onImport = { importing = true },
                onInsights = {}, onFirst = {},
            )
        }
        compose.onNodeWithContentDescription("Actions for The Book").performClick()
        compose.onNodeWithText("Search catalog").performClick()
        compose.onNodeWithContentDescription("Actions for The Book").performClick()
        compose.onNodeWithText("Import EPUB").performClick()
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle {
            assertThat(search).isEqualTo("The Book")
            assertThat(importing).isTrue()
            assertThat(store.state.value.items.single().status).isEqualTo(QueueStatus.PENDING)
        }
    }
}
