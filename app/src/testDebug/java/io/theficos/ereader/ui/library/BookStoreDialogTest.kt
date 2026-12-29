package io.theficos.ereader.ui.library

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.queue.BookStore
import io.theficos.ereader.queue.QueueEdition
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.QueueState
import io.theficos.ereader.queue.QueueStatus
import io.theficos.ereader.queue.QueueStore
import io.theficos.quire.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en-rUS")
class BookStoreDialogTest {
    @get:Rule val compose = createComposeRule()

    private val item = QueueItem(
        title = "The Book", author = "A. Writer", rationale = "Private note",
        edition = QueueEdition("id", "Local", "The Book", "A. Writer", "https://example.org/a",
            language = "it-IT", catalogKey = "k"),
        status = QueueStatus.UNAVAILABLE,
    )
    private val opened = mutableListOf<String>()
    private var handoffs = 0
    private var imported = false
    private var closed = false

    private fun render(fail: Boolean = false) {
        val handler = object : UriHandler {
            override fun openUri(uri: String) {
                if (fail) throw IllegalArgumentException("No browser")
                opened += uri
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides handler) {
                BookStoreDialog(item, onImport = { imported = true }, onDismiss = { closed = true }) { handoffs++ }
            }
        }
    }

    @Test fun protectedDownloadOffersStoreRecoveryFromTheQueue() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val failed = item.copy(status = QueueStatus.FAILED, protectedEpub = true)
        val store = QueueStore(context, "protected")
        compose.setContent {
            ReadingQueueRow(
                item = failed, book = null, state = QueueState(items = listOf(failed)), store = store,
                result = null, onOpen = {}, onSearchCatalog = {}, onImport = { imported = true },
                onInsights = {}, onFirst = {}, onRemove = {},
            )
        }
        compose.onNodeWithText(context.getString(R.string.queue_protected_epub)).assertExists()
        compose.onNodeWithText("Search bookstores").performClick()
        compose.onNodeWithText("Compatibility not verified").assertExists()
    }

    @Test fun onlyChosenStoreReceivesTitleAndAuthor() {
        render()
        compose.onNodeWithText("The Book").assertExists()
        compose.onNodeWithText("A. Writer").assertExists()
        compose.onNodeWithText("Compatibility not verified").assertExists()
        compose.onNodeWithText(BookStore.UNILIBRO.label).assertExists()
        compose.onNodeWithText(BookStore.AMAZON.label).assertDoesNotExist()
        compose.onNodeWithText("All stores, including Amazon").performScrollTo().performClick()
        compose.onNodeWithText("Kindle Unlimited", substring = true).assertExists()
        compose.runOnIdle { assertThat(opened).isEmpty() }
        compose.onNodeWithText(BookStore.AMAZON.label).performScrollTo().performClick()
        compose.runOnIdle {
            assertThat(handoffs).isEqualTo(1)
            assertThat(opened).containsExactly(BookStore.AMAZON.searchUrl("The Book A. Writer", "US"))
        }
    }

    @Test fun languageReordersSuggestionsAndRegionControlsSearch() {
        render()
        compose.onNodeWithText("Book language").performScrollTo().performClick()
        compose.onNodeWithText("German").performClick()
        compose.onNodeWithText(BookStore.THALIA.label).assertExists()
        compose.onNodeWithText(BookStore.UNILIBRO.label).assertDoesNotExist()
        compose.onNodeWithText("Store country").performScrollTo().performClick()
        compose.onNodeWithText("Spain").performClick()
        compose.onNodeWithText(BookStore.KOBO.label).performScrollTo().performClick()
        compose.runOnIdle {
            assertThat(opened).containsExactly(BookStore.KOBO.searchUrl("The Book A. Writer", "ES"))
        }
    }

    @Test fun browserFailureLeavesImportAccessible() {
        render(fail = true)
        compose.onNodeWithText(BookStore.KOBO.label).performScrollTo().performClick()
        compose.onNodeWithText("Could not open the search", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Import EPUB").performClick()
        compose.runOnIdle {
            assertThat(handoffs).isEqualTo(0)
            assertThat(imported).isTrue()
            assertThat(closed).isTrue()
            assertThat(opened).isEmpty()
        }
    }
}
