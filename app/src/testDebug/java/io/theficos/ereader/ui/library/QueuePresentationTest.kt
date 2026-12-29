package io.theficos.ereader.ui.library

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.library.LibraryUploader
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.sideload.SideloadImporter
import io.theficos.ereader.ui.components.CoverImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class QueuePresentationTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    @Test fun smallCoverKeepsBothInitialsOnOneLine() {
        compose.setContent {
            CoverImage(null, "Quer pasticciaccio brutto de via Merulana", "Carlo Emilio Gadda",
                Modifier.size(48.dp, 72.dp))
        }
        compose.onNodeWithText("CG", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            val results = mutableListOf<TextLayoutResult>()
            assertThat(action(results)).isTrue()
            assertThat(results.single().lineCount).isEqualTo(1)
            assertThat(results.single().hasVisualOverflow).isFalse()
        }
    }

    @Test fun queueOptionsKeepListToolsWithoutLibrarySearch() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = QueueStore(ctx, "queue-search")
        val hash = "a".repeat(32)
        val book = Document(1L, DocumentIdentity(contentHash = hash), "Villette", "Charlotte Brontë", "", "", null, 0)
        store.merge(ReadingPlan(collections = mapOf("Next up" to listOf(hash))), listOf(book))
        var opened: Long? = null
        val scope = CoroutineScope(Dispatchers.IO)
        val db = Room.inMemoryDatabaseBuilder(ctx, EReaderDatabase::class.java).build()
        try {
            val importer = SideloadImporter(
                DocumentRepository(db.documentDao()), LibraryUploader(scope) { error("No upload expected") },
                tmp.newFolder("books"), ctx.contentResolver, scope,
            )
            compose.setContent {
                ReadingPlanScreen(
                    owner = store.owner, books = listOf(book), locator = { null }, queueStore = store,
                    sideloadImporter = importer, onSearchCatalog = {}, onInsights = {}, onOpen = { opened = it },
                    onSourceBook = {},
                )
            }
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithText("Import reading lists").assertDoesNotExist()
            compose.onNodeWithText("Next up").assertDoesNotExist()
            compose.onNodeWithContentDescription("Queue options").performClick()
            compose.onNodeWithText("Add Villette").assertDoesNotExist()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithText("Import reading lists").assertExists()
            compose.onNodeWithText("Export reading lists").assertExists()
            compose.onNodeWithText("Pause catalog searches and downloads").performClick()
            compose.runOnIdle { assertThat(store.state.value.paused).isTrue() }
            compose.onNodeWithText("Resume").performClick()
            compose.runOnIdle { assertThat(store.state.value.paused).isFalse() }
            compose.onNodeWithContentDescription("Queue options").performClick()
            compose.onNodeWithText("Collections").performClick()
            compose.onNodeWithText("Next up").assertExists()
            compose.onNodeWithText("Villette").performClick()
            compose.runOnIdle { assertThat(opened).isEqualTo(book.id) }

            store.add(QueueItem("Villette", "Charlotte Brontë", hash = hash))
            val queued = store.state.value.items
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Actions for Villette").performClick()
            compose.onNodeWithText("Remove from queue").performClick()
            compose.runOnIdle { assertThat(store.state.value.items).isEmpty() }
            compose.onNodeWithText("Removed from the reading queue").assertExists()
            compose.onNodeWithText("Undo").performClick()
            compose.waitUntil(10_000) { store.state.value.items == queued }
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test fun importResultsFollowTheChosenOrderAndTheNewestFile() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(Dispatchers.IO)
        val db = Room.inMemoryDatabaseBuilder(ctx, EReaderDatabase::class.java).build()
        try {
            val importer = SideloadImporter(
                DocumentRepository(db.documentDao()), LibraryUploader(scope) { error("No upload expected") },
                tmp.newFolder("imports"), ctx.contentResolver, scope,
            )
            // None of these can be read, so each leaves a row that names it.
            val files = List(40) { android.net.Uri.parse("content://files.example/file-$it.epub") }
            compose.setContent { ImportBatch(files, importer, QueueStore(ctx, "imports"), onPdf = null, close = {}) }
            compose.waitUntil(20_000) { compose.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            compose.onNodeWithText("file-39.epub", substring = true).assertIsDisplayed()
            compose.onNodeWithText("file-0.epub", substring = true).assertDoesNotExist()
            val rows = compose.onAllNodesWithText("file-", substring = true).fetchSemanticsNodes()
                .sortedBy { it.boundsInRoot.top }
                .map { it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text.substringAfter('-').substringBefore('.').toInt() }
            assertThat(rows).isInStrictOrder()
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
