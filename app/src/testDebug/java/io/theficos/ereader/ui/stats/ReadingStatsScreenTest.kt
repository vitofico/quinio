package io.theficos.ereader.ui.stats

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.library.LibraryHttpException
import io.theficos.ereader.data.library.LibraryStatsResponse
import io.theficos.ereader.data.library.TopAuthor
import io.theficos.ereader.data.library.TopTheme
import io.theficos.ereader.data.local.db.BookProgressRow
import io.theficos.ereader.data.local.db.ReadingSessionEntity
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A tall screen, so every card up to the per-book list is composed at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "w411dp-h3000dp")
class ReadingStatsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val figures = LibraryStatsResponse(
        totalBooks = 10,
        finishedCount = 4,
        inProgressCount = 2,
        abandonedCount = 3,
        topAuthors = listOf(TopAuthor("Ursula K. Le Guin", 4)),
        topThemes = listOf(TopTheme("science_fiction", 5, "v3+ insights only")),
        themesCaveat = "Themes are AI-derived",
    )

    /** Ten minutes of reading an hour ago. */
    private val session = System.currentTimeMillis().let { now ->
        ReadingSessionEntity(
            bookKey = "hash",
            title = "A Book",
            author = null,
            startedAt = now - 3_600_000,
            endedAt = now - 3_000_000,
            utcOffsetSeconds = 0,
            activeSeconds = 600,
            progressionRead = 0.05,
            wordsRead = null,
        )
    }
    private val finished = BookProgressRow("hash", percent = 1.0, finishedAt = 1L, abandonedAt = null)

    /** The server's figures from the cache, with a refresh that never ends so they stay. */
    private fun withFigures(repository: ReadingStatsRepository) = ReadingStatsViewModel(
        repository,
        owner = { OWNER },
        fetchLibrary = { CompletableDeferred<LibraryStatsResponse>().await() },
        libraryCache = LibraryStatsCache().apply { lastReady = OWNER to figures },
    )

    private fun withoutServer(repository: ReadingStatsRepository) = ReadingStatsViewModel(
        repository,
        owner = { null },
        fetchLibrary = { error("no server to ask") },
    )

    /** The figures are worked out in the background; only an idle main thread receives them. */
    private fun awaitState(vm: ReadingStatsViewModel) = composeRule.waitUntil(timeoutMillis = 10_000) {
        composeRule.waitForIdle()
        vm.state.value != null
    }

    private fun show(vm: ReadingStatsViewModel) {
        composeRule.setContent { ReadingStatsScreen(viewModel = vm, onBack = {}) }
        awaitState(vm)
    }

    /** Scrolls the statistics list to [text] and checks it is on screen. */
    private fun shows(text: String) {
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        // The library card is one tall item: bring the line itself into view too.
        composeRule.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }

    private fun selectRange(vm: ReadingStatsViewModel, label: String, range: ReadingRange) {
        composeRule.onNodeWithText(label).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.state.value?.range == range
        }
        composeRule.waitForIdle()
    }

    private fun absent(text: String) = composeRule.onAllNodesWithText(text).assertCountEquals(0)

    @Test
    fun `with no sessions the library figures still show`() {
        show(withFigures(fixedReadingStatsRepository()))

        composeRule.onNodeWithText("Reading statistics").assertIsDisplayed()
        composeRule.onNodeWithText("Statistics start now").assertIsDisplayed()
        shows("Abandoned")
        shows("3")
        shows("Ursula K. Le Guin")
        shows("Science fiction")
    }

    @Test
    fun `the server's finished count replaces the device's own`() {
        val vm = withFigures(fixedReadingStatsRepository(listOf(session), listOf(finished)))
        show(vm)
        selectRange(vm, "All", ReadingRange.ALL)
        shows("Total")
        shows("YOUR LIBRARY")
        absent("Books finished")
    }

    @Test
    fun `without a server the device counts finished books and the library card is left out`() {
        val vm = withoutServer(fixedReadingStatsRepository(listOf(session), listOf(finished)))
        show(vm)
        shows("Daily average")
        shows("Reading days")
        absent("Books finished") // The finish in 1970 is outside the initial 30 days.
        selectRange(vm, "All", ReadingRange.ALL)
        shows("Total")
        shows("Books finished")
        absent("YOUR LIBRARY")
    }

    @Test
    fun `a weekly goal keeps the daily value and pauses without recording`() {
        val first = session.copy(activeSeconds = 1800, startedAt = session.startedAt - 86_400_000, endedAt = session.endedAt - 86_400_000)
        val repo = fixedReadingStatsRepository(listOf(first, session.copy(activeSeconds = 1800)))
        val vm = withoutServer(repo)
        val editing = mutableStateOf(false)
        composeRule.setContent {
            if (editing.value) ReadingGoalSettings() else ReadingStatsScreen(vm)
        }
        awaitState(vm)
        absent("Reading statistics")
        absent("LOCAL READING GOAL")
        absent("Target in minutes")
        selectRange(vm, "7 days", ReadingRange.WEEK)
        composeRule.runOnIdle { editing.value = true }
        composeRule.onNodeWithText("Target in minutes").performTextReplacement("20")
        composeRule.onNodeWithText("Use the last 7 days").performClick()
        composeRule.onNodeWithText("Target in minutes").performTextReplacement("60")
        composeRule.runOnIdle { editing.value = false }
        composeRule.onNodeWithText("60 of 60 minutes").performScrollTo().assertIsDisplayed()
        absent("Target in minutes")
        composeRule.onNodeWithText("Goal reached").assertIsDisplayed()
        composeRule.runOnIdle { repo.setRecording(false) }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            // The stats calculation posts its result back to Robolectric's paused main looper.
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.state.value?.recording == false
        }
        composeRule.onNodeWithText("Goal paused while recording is off").performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle { editing.value = true }
        composeRule.onNodeWithText("Use the last 7 days").performClick()
        composeRule.onNodeWithText("20").assertIsDisplayed()
    }

    @Test
    fun `with no sessions and no server a finished book still counts`() {
        show(withoutServer(fixedReadingStatsRepository(progress = listOf(finished))))

        composeRule.onNodeWithText("Statistics start now").assertIsDisplayed()
        shows("Books finished")
        absent("YOUR LIBRARY")
    }

    @Test
    fun `a server without library figures says so and the device counts finished books`() {
        val vm = ReadingStatsViewModel(
            fixedReadingStatsRepository(listOf(session), listOf(finished)),
            owner = { OWNER },
            fetchLibrary = { throw LibraryHttpException(404, "nope") },
        )
        show(vm)

        composeRule.waitUntil(timeoutMillis = 10_000) { vm.library.value is LibraryStatsUiState.Error }
        selectRange(vm, "All", ReadingRange.ALL)
        shows("Books finished")
        shows("Library stats aren't available on this server.")
        shows("Retry")
    }

    @Test
    @Config(qualifiers = "it-w411dp-h3000dp")
    fun `the note about themes is in the app's language, not the server's`() {
        show(withFigures(fixedReadingStatsRepository()))
        shows("Le statistiche tematiche includono i libri con temi identificati dall’IA. Gli approfondimenti meno recenti potrebbero mancare finché non vengono rigenerati.")
        absent("Themes are AI-derived")
    }

    @Test
    fun `activity is refreshed every minute only while the app is on screen`() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        }
        var refreshes = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { ActivityRefresh(syncing = true) { refreshes++ } }
        }
        fun after(ms: Long, count: Int) {
            composeRule.mainClock.advanceTimeBy(ms)
            composeRule.runOnIdle { assertThat(refreshes).isEqualTo(count) }
        }
        after(0, 1)
        after(61_000, 2)
        composeRule.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        after(300_000, 2)
        composeRule.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        after(100, 3)
    }
}
