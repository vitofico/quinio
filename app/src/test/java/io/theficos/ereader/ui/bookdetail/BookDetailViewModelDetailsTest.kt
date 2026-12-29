package io.theficos.ereader.ui.bookdetail

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.ui.localServerTime
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.SIDELOAD_URL_PREFIX
import io.theficos.ereader.data.ai.AiClient
import io.theficos.ereader.data.ai.AiHttpException
import io.theficos.ereader.data.ai.AiRepository
import io.theficos.ereader.data.ai.BookDetailsRepository
import io.theficos.ereader.data.ai.COVER_DRAW
import io.theficos.ereader.data.ai.COVER_FIND
import io.theficos.ereader.data.ai.COVER_KEEP
import io.theficos.ereader.data.ai.COVER_PAINT
import io.theficos.ereader.data.ai.DETAILS_FIELDS
import io.theficos.ereader.data.ai.shownWith
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.ProgressRepository
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.ui.englishContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class BookDetailViewModelDetailsTest {
    private lateinit var db: EReaderDatabase
    private lateinit var server: MockWebServer
    private lateinit var documents: DocumentRepository
    private lateinit var client: AiClient
    private lateinit var ai: AiRepository
    private lateinit var details: BookDetailsRepository
    private val responses = ConcurrentHashMap<String, ConcurrentLinkedQueue<MockResponse>>()
    private val artRequests = ConcurrentLinkedQueue<String>()
    private val lookups = AtomicInteger()
    private val holdTidy = CountDownLatch(1)
    private val viewModels = mutableListOf<BookDetailViewModel>()
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var bookId = 0L

    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EReaderDatabase::class.java)
            .allowMainThreadQueries().build()
        db.openHelper.writableDatabase
        documents = DocumentRepository(db.documentDao())
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path == "/ai/v1/insights/lookup") lookups.incrementAndGet()
                    if (request.path == "/details/v1/tidy") holdTidy.await(10, TimeUnit.SECONDS)
                    if (request.path == "/details/v1/cover-art") {
                        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                        artRequests += body.getValue("request_id").jsonPrimitive.content
                    }
                    return responses[request.path]?.poll() ?: MockResponse().setResponseCode(404)
                }
            }
            start()
        }
        client = AiClient({ server.url("").toString().trimEnd('/') }, OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build(), language = { "en" })
        ai = AiRepository(client, db.insightDao(), appLanguage = { "en" })
        answer("/ai/v1/config", """{"configured":true,"details_supported":true}""")
        answer("/ai/v1/preferences", """{"ai_enabled":true,"style":{"tone":"neutral","language":"auto"}}""")
        runBlocking {
            ai.refresh()
            bookId = documents.insert(
                DocumentIdentity(contentHash = "h"), "dune_frank_herbert", null,
                "${SIDELOAD_URL_PREFIX}v1/h", "/nowhere.epub", null, 0L,
            )
        }
        details = BookDetailsRepository(
            client = client, ai = ai, documents = documents, dao = db.bookDetailsDao(),
            coversDir = File(checkNotNull(System.getProperty("java.io.tmpdir"))), openLibraryHttp = OkHttpClient(),
            showTidied = MutableStateFlow(true), owner = flowOf("reader"), unmetered = MutableStateFlow(true),
            prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("book_details", Context.MODE_PRIVATE),
            scope = repositoryScope,
        )
    }

    @After fun tearDown() {
        holdTidy.countDown()
        try {
            runTest { viewModels.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() } }
        } finally {
            // Repository jobs may still be reading Room after their view model is gone.
            // Drain them before closing the database or starting the next test.
            runBlocking { repositoryScope.coroutineContext[Job]?.cancelAndJoin() }
            runCatching { server.shutdown() }
            db.close()
            Dispatchers.resetMain()
        }
    }

    private fun answer(path: String, body: String, code: Int = 200) {
        responses.getOrPut(path) { ConcurrentLinkedQueue() } += MockResponse().setResponseCode(code).setBody(body)
    }

    private fun viewModel() = BookDetailViewModel(
        documentId = bookId,
        documents = documents,
        progress = ProgressRepository(db.progressDao()),
        ai = ai,
        details = details,
        openOpfBytes = { null },
    ).also { viewModels += it }

    private val tidied = """{"key":"k","book":{"title":"Dune","authors":["Frank Herbert"]},""" +
        """"origins":{"title":"ai","authors":"openlibrary"},"tidy":"done"}"""

    private suspend fun offerCoverChoices(regenerate: Boolean = false) {
        answer("/ai/v1/config", """{"configured":true,"details_supported":true,"cover_choice_supported":true,"cover_painting_supported":true,"cover_regeneration_supported":$regenerate}""")
        answer("/ai/v1/preferences", """{"ai_enabled":true,"style":{"tone":"neutral","language":"auto"}}""")
        ai.refresh()
    }

    @Test fun `an insight waits for the settings and a double retry asks once`() = runTest {
        // The app starts with these two still on their way.
        ai = AiRepository(client, db.insightDao(), appLanguage = { "en" })
        val vm = viewModel()
        vm.state.first { it.document != null }
        assertThat(vm.state.value.insight).isEqualTo(InsightUiState.Hidden)
        answer("/ai/v1/config", """{"configured":true}""")
        answer("/ai/v1/preferences", """{"ai_enabled":true,"style":{"tone":"neutral","language":"auto"}}""")
        answer("/ai/v1/insights/lookup", "{}", code = 503)
        ai.refresh()
        vm.state.first { it.insight is InsightUiState.Error }
        assertThat(lookups.get()).isEqualTo(1)

        answer("/ai/v1/insights/lookup", "{}", code = 503)
        vm.retry()
        vm.retry()
        assertThat(vm.state.value.insight).isEqualTo(InsightUiState.Loading)
        vm.state.first { it.insight is InsightUiState.Error }
        advanceUntilIdle()
        assertThat(lookups.get()).isEqualTo(2)
    }

    @Test fun `Improve details saves metadata without opening the cover sheet`() = runTest {
        offerCoverChoices()
        answer("/details/v1/tidy", tidied)
        val vm = viewModel()
        vm.state.first { it.details.canChooseCover }

        vm.improveDetails()
        assertThat(vm.state.value.details.improving).isTrue()
        holdTidy.countDown()
        val done = vm.state.first { !it.details.improving && it.details.outcome.isNotEmpty() && it.details.shown?.response?.declined == null &&
            it.details.shown?.response?.book?.title == "Dune" }

        assertThat(done.details.outcome.joinToString(" ") { it.asString(englishContext()) }).isEqualTo("Updated: title and authors.")
        assertThat(done.details.shown!!.response.accepted).containsExactlyElementsIn(DETAILS_FIELDS)
        assertThat(done.document!!.shownWith(done.details.shown).title).isEqualTo("Dune")
        assertThat(done.details.coverSheet).isNull()
        assertThat(done.document.shownWith(done.details.shown).coverPath).isNull()
        assertThat(artRequests).isEmpty()
    }

    @Test fun `with nothing to change and no cover to choose there is no preview`() = runTest {
        answer("/details/v1/tidy", """{"key":"k","book":{"title":"dune_frank_herbert"},"origins":{"title":"file"},"tidy":"not_needed"}""")
        holdTidy.countDown()
        val vm = viewModel()
        vm.state.first { it.details.available }

        vm.improveDetails()
        val done = vm.state.first { it.details.outcome.isNotEmpty() }

        assertThat(done.details.coverSheet).isNull()
        assertThat(done.details.outcome.single().asString(englishContext())).isEqualTo("These details already look right.")
        // Nothing was there to reject, so nothing is kept.
        assertThat(db.bookDetailsDao().find(bookId)).isNull()
    }

    @Test fun `a field the tidy would leave empty is not offered as a change`() = runTest {
        bookId = documents.insert(
            DocumentIdentity(contentHash = "h2"), "dune_frank_herbert", "Frank Herbert",
            "${SIDELOAD_URL_PREFIX}v1/h2", "/nowhere2.epub", null, 0L,
        )
        answer("/details/v1/tidy", """{"key":"k","book":{"title":"Dune","authors":[]},"origins":{"title":"ai"},"tidy":"done"}""")
        holdTidy.countDown()
        val vm = viewModel()
        vm.state.first { it.details.available }

        vm.improveDetails()
        val done = vm.state.first { it.details.outcome.isNotEmpty() && it.details.shown?.response?.book?.title == "Dune" }
        assertThat(done.details.outcome.joinToString(" ") { it.asString(englishContext()) }).isEqualTo("Updated: title.")
        assertThat(done.document!!.shownWith(done.details.shown).author).isEqualTo("Frank Herbert")
    }

    @Test fun `the cover sheet can open without tidying metadata`() = runTest {
        offerCoverChoices()
        val vm = viewModel()
        vm.state.first { it.details.canChooseCover }
        vm.openCoverSheet()

        val sheet = vm.state.value.details.coverSheet!!
        assertThat(sheet.options).containsExactly(COVER_KEEP, COVER_FIND, COVER_DRAW, COVER_PAINT).inOrder()
        assertThat(sheet.choice).isEqualTo(COVER_KEEP)
        assertThat(db.bookDetailsDao().find(bookId)).isNull()
    }

    @Test fun `an illustration failure stays in the sheet and the current cover is preserved`() = runTest {
        offerCoverChoices()
        answer("/details/v1/tidy", tidied)
        val vm = viewModel()
        holdTidy.countDown()
        vm.state.first { it.details.canChooseCover }
        vm.improveDetails()
        vm.state.first { !it.details.improving && it.details.shown?.response?.book?.title == "Dune" }
        vm.openCoverSheet()

        vm.chooseCover(COVER_PAINT)
        assertThat(vm.state.value.details.coverSheet!!.loading).isFalse()
        answer("/details/v1/lookup", tidied)
        vm.loadCover()
        val error = vm.state.first { it.details.coverSheet?.error != null }
        assertThat(error.details.coverSheet!!.error!!.asString(englishContext()))
            .isEqualTo("Couldn’t generate the illustration. The current cover is still in use.")
        assertThat(error.details.coverSheet.canSave).isFalse()
        assertThat(error.details.shown!!.response.book.title).isEqualTo("Dune")
        assertThat(error.document!!.shownWith(error.details.shown).coverPath).isNull()
    }

    @Test fun `an illustration stays a preview until explicitly saved and keeps independently chosen metadata`() = runTest {
        offerCoverChoices()
        val vm = viewModel()
        val key = "a".repeat(64)
        val address = "/details/v1/covers/$key?v=quickpreview"
        answer("/details/v1/lookup", """
            {"key":"$key","book":{"title":"Server metadata"},"tidy":"done",
            "cover":{"source":"generated","url":"$address","generated":true,"painted":true}}
        """.trimIndent())
        answer(address, "illustrated")
        vm.state.first { it.details.canChooseCover }
        vm.openCoverSheet()
        vm.chooseCover(COVER_PAINT)
        vm.loadCover()
        val preview = vm.state.first { it.details.coverSheet?.canSave == true }
        assertThat(db.bookDetailsDao().find(bookId)).isNull()
        assertThat(preview.document!!.shownWith(preview.details.shown).coverPath).isNull()

        vm.saveCover()
        val saved = vm.state.first { it.details.coverSheet == null && it.details.shown?.coverPath != null }
        val coverPath = saved.document!!.shownWith(saved.details.shown).coverPath
        assertThat(coverPath).isNotNull()
        assertThat(saved.document.shownWith(saved.details.shown).title).isEqualTo("dune_frank_herbert")

        answer("/details/v1/tidy", tidied)
        holdTidy.countDown()
        vm.improveDetails()
        val updated = vm.state.first { !it.details.improving && it.details.shown?.response?.book?.title == "Dune" }
        assertThat(updated.details.coverSheet).isNull()
        assertThat(updated.document!!.shownWith(updated.details.shown).coverPath).isEqualTo(coverPath)

        vm.closeCoverSheet()
        vm.useOriginalDetails(true)
        val restored = vm.state.first { it.details.stored?.useOriginal == true }
        assertThat(restored.document!!.shownWith(restored.details.shown).title).isEqualTo("dune_frank_herbert")
        assertThat(restored.document.shownWith(restored.details.shown).coverPath).isEqualTo(coverPath)
    }

    @Test fun `another illustration uses a new request and preserves the previous preview on failure`() = runTest {
        offerCoverChoices(regenerate = true)
        val vm = viewModel()
        val path = "/details/v1/cover-art"
        val firstUrl = "/details/v1/covers/${"a".repeat(64)}?v=first"
        val secondUrl = "/details/v1/covers/${"b".repeat(64)}?v=second"
        fun painted(url: String) = """
            {"key":"k","book":{"title":"Server metadata"},"tidy":"not_needed",
            "cover":{"source":"generated","url":"$url","generated":true,"painted":true}}
        """.trimIndent()
        answer(path, """{"key":"k","book":{"title":"Dune"},"tidy":"not_needed","cover":{"painting":true}}""")
        answer(path, painted(firstUrl))
        answer(firstUrl, "first")
        vm.state.first { it.details.canChooseCover }
        vm.openCoverSheet()
        vm.chooseCover(COVER_PAINT)
        vm.loadCover()
        val first = vm.state.first { it.details.coverSheet?.canSave == true }
        val preview = checkNotNull(first.details.coverSheet?.candidate?.path)
        assertThat(artRequests.toList()).containsExactly(artRequests.first(), artRequests.first())

        answer(path, """{"key":"k","book":{"title":"Dune"},"tidy":"not_needed","cover":{},"error":"budget"}""")
        vm.loadCover()
        val failure = vm.state.first { it.details.coverSheet?.error != null }
        assertThat(failure.details.coverSheet?.candidate?.path).isEqualTo(preview)
        assertThat(failure.details.coverSheet?.canSave).isTrue()

        answer(path, painted(secondUrl))
        answer(secondUrl, "second")
        vm.loadCover()
        val second = vm.state.first { it.details.coverSheet?.canSave == true }
        assertThat(second.details.coverSheet?.candidate?.path).isNotEqualTo(preview)
        assertThat(artRequests.toSet()).hasSize(3)
        assertThat(db.bookDetailsDao().find(bookId)).isNull()
        vm.saveCover()
        vm.state.first { it.details.coverSheet == null && it.details.shown?.coverPath != null }
        vm.openCoverSheet()
        assertThat(vm.state.value.details.coverSheet?.currentIsIllustrated).isTrue()
    }

    @Test fun `a spent allowance says when it renews`() = runTest {
        answer("/details/v1/tidy", """{"detail":{"used":5,"limit":5,"resets_at":"2026-12-01T00:00:00+00:00"}}""", code = 429)
        holdTidy.countDown()
        val vm = viewModel()
        vm.state.first { it.details.available }

        vm.improveDetails()
        val failed = vm.state.first { it.details.outcome.isNotEmpty() }

        assertThat(failed.details.outcome.single().asString(englishContext()))
            .isEqualTo("You’ve used up your AI allowance. It renews on ${localServerTime("2026-12-01T00:00:00+00:00")}.")
        assertThat(failed.details.stored).isNull()
    }

    @Test fun `a spent regeneration limit is named as such`() = runTest {
        answer("/details/v1/tidy", """{"detail":{"used":3,"limit":3,"resets_at":"2026-12-01T00:00:00+00:00","cap":"regenerate"}}""", code = 429)
        holdTidy.countDown()
        val vm = viewModel()
        vm.state.first { it.details.available }

        vm.improveDetails()
        val failed = vm.state.first { it.details.outcome.isNotEmpty() }

        assertThat(failed.details.outcome.single().asString(englishContext()))
            .isEqualTo("You’ve reached today’s limit of 3 regenerations. It renews on ${localServerTime("2026-12-01T00:00:00+00:00")}.")
    }

    @Test fun `Use original is remembered for the book`() = runTest {
        answer("/details/v1/tidy", tidied)
        holdTidy.countDown()
        val vm = viewModel()
        vm.state.first { it.details.available }
        vm.improveDetails()
        vm.state.first { !it.details.improving && it.details.shown?.response?.book?.title == "Dune" }

        vm.useOriginalDetails(true)
        vm.state.first { it.details.stored?.useOriginal == true }

        val reopened = viewModel().state.first { it.details.stored != null }
        assertThat(reopened.details.shown).isNull()
    }

    @Test fun `tidy failures read as the reader's words`() {
        val en = englishContext()
        fun message(e: Throwable) = tidyErrorMessage(e).asString(en)
        assertThat(message(AiHttpException(429, """{"detail":"monthly_ai_quota_exhausted"}""")))
            .isEqualTo("You’ve used up your AI allowance for now.")
        assertThat(message(AiHttpException(429, """{"detail":"details_rate_limited"}""", retryAfterSeconds = 20)))
            .isEqualTo("The server is busy. Try again in a moment.")
        assertThat(message(AiHttpException(409, """{"detail":"ai_not_opted_in"}""")))
            .isEqualTo("AI isn’t available for your account right now. Check AI features in Settings.")
        assertThat(message(AiHttpException(404, "{}"))).isEqualTo("This server doesn’t tidy book details right now.")
        assertThat(message(IOException("offline"))).isEqualTo("Couldn't reach the server. Check the sync URL and your connection.")
        assertThat(message(AiHttpException(502, "{}"))).isEqualTo("Couldn’t tidy the details. Try again later.")
    }
}
