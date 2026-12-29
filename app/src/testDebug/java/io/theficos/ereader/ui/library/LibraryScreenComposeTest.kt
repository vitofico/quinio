package io.theficos.ereader.ui.library

import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.Progress
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.ProgressRepository
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.data.sync.SyncClient
import io.theficos.ereader.data.sync.SyncOrchestrator
import io.theficos.ereader.queue.QueueStore
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "w360dp-h640dp")
class LibraryScreenComposeTest {
    @get:Rule val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: EReaderDatabase
    private lateinit var viewModel: LibraryViewModel
    private lateinit var workManager: WorkManager
    private lateinit var back: OnBackPressedDispatcher

    @Before fun setUp() {
        // The screen asks for a sync when it opens.
        workManager = try {
            WorkManager.getInstance(context)
        } catch (_: IllegalStateException) {
            WorkManager.initialize(context, Configuration.Builder().build())
            WorkManager.getInstance(context)
        }
        db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java).allowMainThreadQueries().build()
        db.openHelper.writableDatabase
        viewModel = LibraryViewModel(
            docs = DocumentRepository(db.documentDao()),
            progress = ProgressRepository(db.progressDao()),
            syncOrchestrator = SyncOrchestrator(
                client = SyncClient(OkHttpClient()), progressDao = db.progressDao(),
                documentRepo = DocumentRepository(db.documentDao()), syncState = db.syncStateDao(),
                sessionProvider = { null },
            ),
            booksDir = File("unused"),
            libraryPreferencesStore = LibraryPreferencesStore(context),
        )
    }

    @After fun tearDown() {
        viewModel.viewModelScope.cancel()
        workManager.cancelAllWork().result.get(10, TimeUnit.SECONDS)
        db.close()
    }

    private fun seed(title: String, percent: Double = 0.0, finished: Boolean = false) = runBlocking {
        val id = DocumentRepository(db.documentDao()).insert(
            DocumentIdentity(contentHash = title), title, null, "", "missing", null, 0L,
        )
        if (percent > 0) {
            ProgressRepository(db.progressDao())
                .save(Progress(id, "loc", percent, 100L, finishedAt = if (finished) 100L else null))
        }
    }

    private fun show(waitFor: String) {
        compose.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            LibraryScreen(
                queueStore = QueueStore(context, "library"), viewModel = viewModel, onOpenBook = {},
                contentPadding = PaddingValues(),
            )
        }
        await(waitFor)
    }

    private fun await(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun `search takes the keyboard, shows only matches and closes with Back`() {
        seed("Villette", percent = 0.4)
        repeat(30) { seed("Filler $it") }
        show("CONTINUE READING")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)

        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).assertIsDisplayed().assertIsFocused().performTextInput("filler 7")
        await("Filler 7")
        compose.onNodeWithText("CONTINUE READING").assertDoesNotExist()
        compose.onNodeWithText("Filler 8").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()

        compose.runOnUiThread { back.onBackPressed() }
        await("CONTINUE READING")
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertThat(viewModel.query.value).isEmpty()
    }

    @Test fun `the menus say what is chosen`() {
        seed("Villette")
        show("Villette")
        compose.onNodeWithContentDescription("Sort").performClick()
        compose.onNodeWithText("Recently read").assertIsSelected()
        compose.onNodeWithText("Title").assertIsNotSelected().performClick()
        compose.onNodeWithContentDescription("Sort").performClick()
        compose.onNodeWithText("Title").assertIsSelected().performClick()

        compose.onNodeWithContentDescription("Abandoned books hidden").performClick()
        compose.onNodeWithText("Show finished").assertIsOn()
        compose.onNodeWithText("Show abandoned").assertIsOff()
    }

    @Test fun `a shelf the filters empty offers its books back`() {
        seed("Villette", percent = 1.0, finished = true)
        viewModel.toggleShowFinished()
        show("The filter is hiding 1 book.")
        compose.onNodeWithText("Show them").performClick()
        await("Villette")
        assertThat(viewModel.showAbandoned.value).isTrue()
    }

    @Test fun `a book is named once and its restart choice answers on its label`() {
        seed("Villette")
        show("Villette")
        compose.onNodeWithText("Villette").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Villette")),
        )
        compose.onNodeWithContentDescription("Actions for Villette").performClick()
        compose.onNodeWithText("Restart book").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Also delete the downloaded copy").assertIsOff().performClick().assertIsOn()
    }

    @Test fun `a phone fits three books in a row`() = assertThat(booksInFirstRow()).isEqualTo(3)

    @Test @Config(qualifiers = "w1000dp-h800dp")
    fun `a wide window fits more books in a row`() = assertThat(booksInFirstRow()).isEqualTo(9)

    private fun booksInFirstRow(): Int {
        repeat(12) { seed("Book ${'A' + it}") }
        show("Book A")
        val tops = ('A'..'L').mapNotNull { letter ->
            compose.onAllNodesWithText("Book $letter").fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top
        }
        return tops.count { it == tops.min() }
    }
}
