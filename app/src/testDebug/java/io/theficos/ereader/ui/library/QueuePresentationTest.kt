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
        compose.onNodeWithText("CG").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            val results = mutableListOf<TextLayoutResult>()
            assertThat(action(results)).isTrue()
            assertThat(results.single().lineCount).isEqualTo(1)
            assertThat(results.single().hasVisualOverflow).isFalse()
        }
    }

    @Test fun libraryTitlesAppearOnlyAfterAnExplicitSearch() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = QueueStore(ctx, "queue-search")
        val book = Document(1L, DocumentIdentity(contentHash = "ab12"), "Villette", "Charlotte Brontë", "", "", null, 0)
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
                    sideloadImporter = importer, onSearchCatalog = {}, onInsights = {}, onOpen = {},
                    onBack = {}, onSourceBook = {},
                )
            }
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithText("Queue options").performClick()
            compose.onNodeWithText("Add Villette").assertDoesNotExist()
            compose.onNode(hasSetTextAction()).performTextInput(" bront ")
            compose.onNodeWithText("Add Villette").performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            assertThat(store.state.value.items.single().hash).isEqualTo("ab12")
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
