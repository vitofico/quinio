package io.theficos.ereader.ui.catalog

import io.theficos.ereader.testing.awaitRequest
import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.auth.CalibreCredentialStore
import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.data.library.LibraryUploader
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.data.local.db.SyncStateEntity
import io.theficos.ereader.data.opds.OpdsHttpClient
import io.theficos.ereader.data.ai.CatalogInsightStash
import io.theficos.ereader.di.catalogInsightScope
import io.theficos.ereader.queue.InvalidDownloadedEpub
import io.theficos.ereader.queue.QueueCatalogChanged
import io.theficos.ereader.queue.QueueDownload
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.QueueSource
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.data.opds.CLEARTEXT_BLOCKED_MESSAGE
import io.theficos.ereader.data.opds.OpdsClient
import io.theficos.ereader.ui.englishContext
import io.theficos.ereader.ui.uiText
import io.theficos.ereader.sideload.writeTestEpub
import io.theficos.quire.R
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class CatalogViewModelTest {
    private lateinit var server: MockWebServer
    private lateinit var db: EReaderDatabase
    private lateinit var docs: DocumentRepository
    private lateinit var booksDir: File
    private lateinit var context: Context
    private lateinit var credentialStore: CalibreCredentialStore
    private lateinit var opdsClient: OpdsClient
    private var enqueueCount = 0

    @Before fun setUp() {
        FakeAndroidKeyStore.setup()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer().apply { start() }
        db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        // Open now, on the test thread. Left to a Room worker, the open can deadlock
        // with tearDown's close() when the test ends first.
        db.openHelper.writableDatabase
        docs = DocumentRepository(db.documentDao())
        // Unique books dir per run; cleaned up in tearDown.
        booksDir = File.createTempFile("books", "").apply {
            delete(); mkdirs()
        }
        val okHttp = OkHttpClient()
        opdsClient = OpdsClient(okHttp)
        // Don't store credentials; the visible OPDS pane only loads when baseUrl is non-blank,
        // so leaving the store empty avoids any spurious feed fetch.
        credentialStore = CalibreCredentialStore(context)
        credentialStore.clear()
        enqueueCount = 0
    }

    @After fun tearDown() {
        // Reset the Main dispatcher unconditionally — if any of the cleanup
        // steps throw, an un-reset Main pollutes the next test's setMain() and
        // cascades lateinit failures across the suite.
        try {
            runTest {
                viewModels.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            }
        } finally {
            runCatching { db.close() }
            runCatching { server.shutdown() }
            runCatching { booksDir.deleteRecursively() }
            Dispatchers.resetMain()
        }
    }

    /**
     * View models a test built, cancelled when that test ends.
     *
     * A [CatalogViewModel] collects `accountFlow` from `viewModelScope` for as
     * long as it lives. Left running past its own test, that collector wakes on
     * the next account this suite saves and touches a Main dispatcher another
     * test is busy resetting — "Dispatchers.Main is used concurrently with
     * setting it", failing a test that has nothing to do with the leak.
     */
    private val viewModels = mutableListOf<CatalogViewModel>()

    private fun track(vm: CatalogViewModel): CatalogViewModel = vm.also { viewModels += it }

    private fun validEpubBytes(): ByteArray {
        val file = File.createTempFile("catalog-test", ".epub")
        return try {
            writeTestEpub(file, "urn:uuid:catalog-book", "Test Book").readBytes()
        } finally {
            file.delete()
        }
    }

    private fun feedXml(epubUrl: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom" xmlns:opds="http://opds-spec.org/2010/catalog" xmlns:dc="http://purl.org/dc/terms/">
          <id>urn:test:feed</id>
          <title>Test Feed</title>
          <updated>2026-05-09T00:00:00Z</updated>
          <link rel="self" href="/opds" type="application/atom+xml;profile=opds-catalog;kind=acquisition"/>
          <entry>
            <title>Test Book</title>
            <id>urn:test:1</id>
            <updated>2026-05-09T00:00:00Z</updated>
            <author><name>Test Author</name></author>
            <dc:identifier>urn:uuid:11111111-1111-1111-1111-111111111111</dc:identifier>
            <link rel="http://opds-spec.org/acquisition" href="$epubUrl" type="application/epub+zip"/>
          </entry>
        </feed>
    """.trimIndent()

    // The OPDS and EPUB fetches run on the real IO dispatcher, so these await the
    // state the view model settles on instead of advancing a test scheduler. They
    // set no deadline of their own: whichever test runs first in the class pays
    // for cold class loading and the first Room open, over a second on an idle
    // machine, so a fixed per-step timeout measured the machine, not the code.
    // runTest's own timeout still fails a real hang.

    /** The loaded feed. A load error fails at once instead of waiting out the timeout. */
    private suspend fun awaitLoaded(vm: CatalogViewModel): CatalogUiState.Loaded {
        val s = vm.state.first { it is CatalogUiState.Loaded || it is CatalogUiState.Error }
        return s as? CatalogUiState.Loaded ?: error("the catalog failed to load: $s")
    }

    private fun worker(uploader: LibraryUploader? = null, stash: CatalogInsightStash? = null) =
        QueueDownload(
            credentialStore, OpdsHttpClient(credentialStore), booksDir, docs,
            db.documentDao(), { enqueueCount++ }, uploader, stash,
        )

    private suspend fun queuedPublication(vm: CatalogViewModel = newViewModel()): QueueItem {
        val pub = awaitLoaded(vm).feed.publications.single()
        val catalog = requireNotNull(vm.activeCatalog.value)
        val store = QueueStore(context, "catalog-test")
        vm.enqueue(catalog, pub, store)
        return store.state.value.items.single()
    }

    @Test fun `successful download enqueues sync and keeps the cursors`() = runTest {
        // Only a Quinio login has a server to sync with.
        credentialStore.saveBearerAccount("https://quire.example", "a@b.c", "tok")
        db.syncStateDao().set(SyncStateEntity(tableName = "highlights", lastPulledAt = 12345L))

        serveCatalogAndLibrary()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/opds").toString()))
        val item = queuedPublication()
        assertThat(worker().fetch(item) { _, _ -> }.title).isEqualTo(item.title)

        // The sync itself pulls progress from the start for a new book. Highlights need no second download.
        assertThat(db.syncStateDao().lastPulled("highlights")).isEqualTo(12345L)
        assertThat(enqueueCount).isEqualTo(1)
    }

    // -- PR-ζ: promote sequencing (Lock #13) ---------------------------------

    @Test fun `a missing AI repository retains the catalog insight for a later retry`() = runTest {
        serveCatalogAndLibrary()
        credentialStore.saveBasicAccount(server.url("/").toString().trimEnd('/'), "u", "p")
        val item = queuedPublication()
        val subject = requireNotNull(credentialStore.getAccount()?.catalogInsightScope(credentialStore.catalogAccount()))
        val href = requireNotNull(item.edition).url
        val stash = CatalogInsightStash()
        stash.stash(subject, href, io.theficos.ereader.data.ai.CatalogInsightStashEntry(
            catalogIdentity = io.theficos.ereader.core.model.DocumentIdentity(metadataId = "opds-href:abc"),
            tone = "neutral", language = "auto",
        ))
        worker(stash = stash).fetch(item) { _, _ -> }
        assertThat(stash.peek(subject, href)).isNotNull()
    }

    @Test fun `catalog taps persist a single request without starting a foreground download`() = runTest {
        serveCatalogAndLibrary()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/catalog").toString()))
        val vm = newViewModel()
        val item = queuedPublication(vm)
        val store = QueueStore(context, "catalog-test")
        vm.enqueue(requireNotNull(vm.activeCatalog.value), awaitLoaded(vm).feed.publications.single(), store)
        assertThat(store.state.value.items).containsExactly(item)
        assertThat(item.source).isEqualTo(QueueSource.CATALOG)
        assertThat(item.edition?.catalogId).isEqualTo(vm.activeCatalog.value?.id)
        assertThat(item.edition?.url).isEqualTo(server.url("/book.epub").toString())
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(docs.observeLibrary().first()).isEmpty()
    }

    @Test fun `switching the browsed catalog keeps the queued login and original catalog id`() = runTest {
        serveCatalogAndLibrary()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/catalog").toString(), "first", "pw"))
        val item = queuedPublication()
        val another = SavedCatalog(SavedCatalog.newId(), "Another",
            AccountCredentials.OpdsOnly(server.url("/other").toString(), "second", "pw"))
        credentialStore.saveCatalog(another)
        credentialStore.setActiveCatalog(another.id)
        val book = worker().fetch(item) { _, _ -> }
        assertThat(db.documentDao().findById(book.id)?.catalogId).isEqualTo(item.edition?.catalogId)
        val requests = List(server.requestCount) { server.awaitRequest() }
        val download = requests.single { it.path == "/book.epub" }
        assertThat(download.getHeader("Authorization")).isEqualTo(Credentials.basic("first", "pw"))
    }

    @Test fun `a changed catalog endpoint rejects its stale request before fetching`() = runTest {
        serveCatalogAndLibrary()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/catalog").toString()))
        val item = queuedPublication()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/replacement").toString()))
        val failure = runCatching { worker().fetch(item) { _, _ -> } }.exceptionOrNull()
        assertThat(failure).isInstanceOf(QueueCatalogChanged::class.java)
        assertThat(docs.observeLibrary().first()).isEmpty()
        assertThat(booksDir.listFiles().orEmpty()).isEmpty()
    }

    @Test fun `removal at the last byte prevents the library handoff`() = runTest {
        serveCatalogAndLibrary()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/catalog").toString()))
        val item = queuedPublication()
        var requested = true
        val failure = runCatching {
            worker().fetch(item, requested = { requested }) { _, _ -> requested = false }
        }.exceptionOrNull()
        assertThat(failure).isInstanceOf(kotlinx.coroutines.CancellationException::class.java)
        assertThat(docs.observeLibrary().first()).isEmpty()
        assertThat(booksDir.listFiles().orEmpty()).isEmpty()
    }

    @Test fun `retrying an imported job reuses the saved book and restores a missing copy`() = runTest {
        serveCatalogAndLibrary()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/catalog").toString()))
        val item = queuedPublication()
        val first = worker().fetch(item) { _, _ -> }
        val requests = server.requestCount
        val retry = worker().fetch(item) { _, _ -> }
        assertThat(retry.id).isEqualTo(first.id)
        assertThat(server.requestCount).isEqualTo(requests)
        assertThat(File(first.localPath).delete()).isTrue()
        val restored = worker().fetch(item) { _, _ -> }
        assertThat(restored.id).isEqualTo(first.id)
        assertThat(File(restored.localPath).isFile).isTrue()
        assertThat(docs.observeLibrary().first()).hasSize(1)
        assertThat(booksDir.listFiles().orEmpty()).hasLength(1)
    }

    // ---------- issue #101: generic OPDS catalogs ----------

    /**
     * Serves the same acquisition feed at every path, so a root load succeeds
     * whatever URL the view model decides to fetch. The test then asserts on
     * which path was actually requested.
     */
    private fun serveFeedAtEveryPath() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse = MockResponse()
                .setHeader("Content-Type", "application/atom+xml")
                .setBody(feedXml(server.url("/book.epub").toString()))
        }
    }

    private fun newViewModel(
        client: OpdsClient = opdsClient,
        pullCatalogs: suspend () -> Unit = {},
        opened: Boolean = true,
    ) = track(
        CatalogViewModel(
            client = client,
            docs = docs,
            credentialStore = credentialStore,
            catalogPreferencesStore = CatalogPreferencesStore(context),
            pullCatalogs = pullCatalogs,
        )
    ).also { if (opened) it.onOpened() }

    /** First request the view model made, or a failure if it made none. */
    private fun firstRequestPath(): String {
        val recorded = server.takeRequest(10, TimeUnit.SECONDS)
            ?: error("the view model never issued a request")
        return checkNotNull(recorded.path)
    }

    @Test fun `opds account loads the catalog url verbatim`() = runTest {
        serveFeedAtEveryPath()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/api/opds/TEST-KEY").toString()))
        newViewModel().loadRoot()

        assertThat(firstRequestPath()).isEqualTo("/api/opds/TEST-KEY")
    }

    @Test fun `opds account does not append the catalog suffix`() = runTest {
        serveFeedAtEveryPath()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/api/opds/TEST-KEY").toString()))
        newViewModel().loadRoot()

        assertThat(firstRequestPath()).doesNotContain("/api/opds/TEST-KEY/opds")
    }

    @Test fun `virtual sources do not fetch OPDS or watch catalog changes`() = runTest {
        serveFeedAtEveryPath()
        val first = SavedCatalog(SavedCatalog.newId(), "First", AccountCredentials.OpdsOnly(server.url("/first").toString()))
        val second = SavedCatalog(SavedCatalog.newId(), "Second", AccountCredentials.OpdsOnly(server.url("/second").toString()))
        credentialStore.saveCatalog(first)
        credentialStore.saveCatalog(second)
        credentialStore.setActiveCatalog(first.id)
        var pulls = 0
        val vm = newViewModel(pullCatalogs = { pulls++ }, opened = false)
        assertThat(vm.state.value).isEqualTo(CatalogUiState.Idle)
        assertThat(pulls).isEqualTo(0)
        vm.onOpened("one")
        awaitLoaded(vm)
        vm.onClosed()
        vm.selectCatalog(second.id)
        assertThat(awaitLoaded(vm).url).isEqualTo(server.url("/first").toString())
        assertThat(server.requestCount).isEqualTo(1)
        vm.onOpened("one", restoreSelection = true)
        assertThat(vm.activeCatalog.value?.id).isEqualTo(first.id)
        assertThat(server.requestCount).isEqualTo(1)
        vm.onClosed()
        vm.selectCatalog(second.id)
        vm.onOpened("two", restoreSelection = true)
        assertThat(awaitLoaded(vm).url).isEqualTo(server.url("/second").toString())
        assertThat(pulls).isEqualTo(3)
    }

    @Test fun `catalog notification overrides a saved feed and removal restores a valid fallback`() = runTest {
        serveFeedAtEveryPath()
        val first = SavedCatalog(SavedCatalog.newId(), "First", AccountCredentials.OpdsOnly(server.url("/first").toString()))
        val second = SavedCatalog(SavedCatalog.newId(), "Second", AccountCredentials.OpdsOnly(server.url("/second").toString()))
        credentialStore.saveCatalog(first)
        credentialStore.saveCatalog(second)
        val prefs = CatalogPreferencesStore(context)
        prefs.saveCatalogId("owner", first.id)
        val vm = newViewModel(opened = false)

        // Notification explicitly sets the active id before opening the catalog.
        credentialStore.setActiveCatalog(second.id)
        vm.onOpened("owner", restoreSelection = false)
        assertThat(awaitLoaded(vm).url).isEqualTo(server.url("/second").toString())
        assertThat(prefs.catalogId("owner")).isEqualTo(second.id)
        vm.onClosed()

        credentialStore.removeCatalog(second.id)
        vm.onOpened("owner", restoreSelection = true)
        assertThat(awaitLoaded(vm).url).isEqualTo(server.url("/first").toString())
        assertThat(prefs.catalogId("owner")).isEqualTo(first.id)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test fun `direct requests and searches override the remembered source for this owner`() {
        val prefs = CatalogPreferencesStore(context)
        prefs.selectSource("one", CatalogSource.QUEUE)
        prefs.selectSource("two", CatalogSource.HOSTED)
        val restored = CatalogPreferencesStore(context)
        assertThat(restored.source("one")).isEqualTo(CatalogSource.QUEUE)
        assertThat(restored.source("two")).isEqualTo(CatalogSource.HOSTED)
        assertThat(restored.source("three")).isEqualTo(CatalogSource.OPDS)
        assertThat(resolveCatalogSource(restored.source("one"), CatalogSource.HOSTED, null, true))
            .isEqualTo(CatalogSource.HOSTED)
        assertThat(resolveCatalogSource(restored.source("two"), null, null, false))
            .isEqualTo(CatalogSource.OPDS)
        assertThat(resolveCatalogSource(restored.source("two"), CatalogSource.QUEUE, "Dune", true))
            .isEqualTo(CatalogSource.OPDS)
    }

    @Test fun `choosing another catalog loads it`() = runTest {
        serveFeedAtEveryPath()
        val first = SavedCatalog(SavedCatalog.newId(), "First", AccountCredentials.OpdsOnly(server.url("/first").toString()))
        val second = SavedCatalog(SavedCatalog.newId(), "Second", AccountCredentials.OpdsOnly(server.url("/second").toString()))
        credentialStore.saveCatalog(first)
        credentialStore.saveCatalog(second)
        credentialStore.setActiveCatalog(first.id)
        var pulls = 0
        val vm = newViewModel(pullCatalogs = { pulls++ })
        assertThat(firstRequestPath()).isEqualTo("/first")
        assertThat(awaitLoaded(vm).url).isEqualTo(server.url("/first").toString())
        assertThat(vm.catalogs.value.map { it.id }).containsExactly(first.id, second.id).inOrder()

        vm.selectCatalog(second.id)

        assertThat(firstRequestPath()).isEqualTo("/second")
        assertThat(vm.state.first { it is CatalogUiState.Loaded && it.url == server.url("/second").toString() })
            .isNotNull()
        assertThat(vm.activeCatalog.value?.id).isEqualTo(second.id)
        assertThat(pulls).isEqualTo(1)
    }

    @Test fun `a catalog whose login the server could not read says where to enter it`() = runTest {
        credentialStore.saveBearerAccount(server.url("/").toString(), "a@b.c", "tok")
        val owner = credentialStore.getAccount() as AccountCredentials.Bearer
        val locked = SavedCatalog(SavedCatalog.newId(), "Locked", null, remoteUpdatedAt = "t1", needsLogin = true)
        credentialStore.applyAccountCatalogs(owner, "1") { listOf(locked) }
        credentialStore.setActiveCatalog(locked.id)

        val vm = newViewModel()
        vm.loadRoot()
        val error = vm.state.first { it is CatalogUiState.Error } as CatalogUiState.Error
        assertThat(error.message.asString(englishContext())).isEqualTo(
            englishContext().getString(R.string.catalog_needs_login, "Locked"),
        )
        assertThat(server.takeRequest(250, TimeUnit.MILLISECONDS)).isNull()
    }

    @Test fun `calibre account still appends the opds suffix`() = runTest {
        serveFeedAtEveryPath()
        credentialStore.saveBasicAccount(server.url("/").toString().trimEnd('/'), "u", "p")
        newViewModel().loadRoot()

        assertThat(firstRequestPath()).isEqualTo("/opds")
    }

    // ---------- issue #154: credential changes at the same catalog URL ----------

    private suspend fun assertOpdsCredentialChangeReloads(
        initialUsername: String?,
        initialPassword: String?,
    ) {
        val catalogUrl = server.url("/catalog").toString()
        val expectedAuth = Credentials.basic("reader", "correct-password")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse =
                if (req.getHeader("Authorization") == expectedAuth) {
                    MockResponse()
                        .setHeader("Content-Type", "application/atom+xml")
                        .setBody(feedXml(server.url("/book.epub").toString()))
                } else {
                    MockResponse().setResponseCode(401)
                }
        }
        val authenticatedClient = OpdsClient(OpdsHttpClient(credentialStore).okHttp)
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(catalogUrl, initialUsername, initialPassword))
        val vm = newViewModel(client = authenticatedClient)
        val error = vm.state.first { it is CatalogUiState.Error } as CatalogUiState.Error
        assertThat(error.message.asString(englishContext())).contains("401")
        assertThat(firstRequestPath()).isEqualTo("/catalog")

        credentialStore.useCatalog(AccountCredentials.OpdsOnly(catalogUrl, "reader", "correct-password"))

        val retry = server.takeRequest(10, TimeUnit.SECONDS)
            ?: error("changing OPDS credentials did not reload the catalog")
        assertThat(retry.path).isEqualTo("/catalog")
        assertThat(retry.getHeader("Authorization")).isEqualTo(expectedAuth)
        assertThat(awaitLoaded(vm).url).isEqualTo(catalogUrl)
        assertThat(server.requestCount).isEqualTo(2)

        // StateFlow compares the full account, so saving identical credentials
        // must keep the loaded feed and avoid another request.
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(catalogUrl, "reader", "correct-password"))
        assertThat(vm.state.value).isInstanceOf(CatalogUiState.Loaded::class.java)
        assertThat(server.takeRequest(250, TimeUnit.MILLISECONDS)).isNull()
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test fun `correcting an opds password reloads the same catalog url after a 401`() = runTest {
        assertOpdsCredentialChangeReloads("reader", "wrong-password")
    }

    @Test fun `correcting an opds username reloads the same catalog url after a 401`() = runTest {
        assertOpdsCredentialChangeReloads("wrong-reader", "correct-password")
    }

    @Test fun `adding opds credentials reloads the same catalog url after a 401`() = runTest {
        assertOpdsCredentialChangeReloads(null, null)
    }

    @Test fun `a blocked http catalog explains itself instead of quoting the exception`() = runTest {
        // Stand in for the platform: on device this is what OkHttp raises when
        // the network security policy refuses a cleartext request (issue #101).
        val blocked = OpdsClient(
            OkHttpClient.Builder()
                .addInterceptor {
                    throw java.net.UnknownServiceException(
                        "CLEARTEXT communication to books.example.com not permitted by " +
                            "network security policy",
                    )
                }
                .build(),
        )
        val vm = track(CatalogViewModel(
            client = blocked,
            docs = docs,
            credentialStore = credentialStore,
            catalogPreferencesStore = CatalogPreferencesStore(context),
        ))
        vm.load("http://books.example.com/opds")

        val state = vm.state.first { it is CatalogUiState.Error } as CatalogUiState.Error
        assertThat(state.message.asString(englishContext())).isEqualTo(CLEARTEXT_BLOCKED_MESSAGE)
        assertThat(state.message.asString(englishContext())).doesNotContain("CLEARTEXT communication")
    }

    @Test fun `no account shows a scheme-neutral error`() = runTest {
        credentialStore.clear()
        val vm = newViewModel()
        vm.loadRoot()

        val state = vm.state.value as CatalogUiState.Error
        assertThat(state.message.asString(englishContext())).doesNotContain("calibre-web")
        assertThat(state.message.asString(englishContext())).contains("Settings")
    }

    @Test fun `retry after a transient failure reloads the failed feed url`() = runTest {
        val vm = newViewModel()
        val url = server.url("/nested-feed").toString()
        server.enqueue(MockResponse().setResponseCode(503))
        vm.load(url)
        val error = vm.state.first { it is CatalogUiState.Error } as CatalogUiState.Error
        assertThat(error.url).isEqualTo(url)
        assertThat(error.canGoBack).isFalse()
        assertThat(firstRequestPath()).isEqualTo("/nested-feed")

        server.enqueue(MockResponse().setBody(feedXml(server.url("/book.epub").toString())))
        vm.retry()

        assertThat(awaitLoaded(vm).url).isEqualTo(url)
        assertThat(firstRequestPath()).isEqualTo("/nested-feed")
    }

    @Test fun `back cancels a refreshing subsection and keeps the cached parent`() = runTest {
        val root = server.url("/root").toString()
        val section = server.url("/section").toString()
        val response = feedXml(server.url("/book.epub").toString())
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        var sectionCalls = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse {
                if (req.path == "/section" && ++sectionCalls == 2) {
                    started.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                return MockResponse().setBody(response)
            }
        }
        val vm = newViewModel()
        vm.load(root)
        awaitLoaded(vm)
        vm.load(section)
        assertThat(awaitLoaded(vm).url).isEqualTo(section)
        val scope = checkNotNull(vm.viewModelScope.coroutineContext[Job])
        val previous = scope.children.toSet()
        vm.refresh()
        val refresh = try {
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue()
            assertThat(vm.isRefreshing.value).isTrue()
            val active = scope.children.single { it !in previous }
            assertThat(vm.back()).isTrue()
            assertThat(vm.isRefreshing.value).isFalse()
            active
        } finally {
            release.countDown()
        }
        refresh.join()
        assertThat(refresh.isCancelled).isTrue()
        assertThat(awaitLoaded(vm).url).isEqualTo(root)
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test fun `failed subsection navigation can return to the cached parent without network`() = runTest {
        val vm = newViewModel()
        val root = server.url("/opds").toString()
        server.enqueue(MockResponse().setBody(feedXml(server.url("/book.epub").toString())))
        vm.load(root)
        awaitLoaded(vm)
        server.enqueue(MockResponse().setResponseCode(503))
        vm.load(server.url("/broken-section").toString())
        val error = vm.state.first { it is CatalogUiState.Error } as CatalogUiState.Error
        assertThat(error.canGoBack).isTrue()

        assertThat(vm.back()).isTrue()

        assertThat(awaitLoaded(vm).url).isEqualTo(root)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test fun `retry repeats a search whose OpenSearch descriptor failed without losing the query`() = runTest {
        var descriptors = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse = when (req.path?.substringBefore('?')) {
                "/opds" -> MockResponse().setBody(
                    feedXml(server.url("/book.epub").toString()).replace(
                        "<link rel=\"self\"",
                        "<link rel=\"search\" href=\"/search.xml\" type=\"application/opensearchdescription+xml\"/><link rel=\"self\"",
                    ),
                )
                "/search.xml" -> if (descriptors++ == 0) MockResponse().setResponseCode(503) else MockResponse().setBody(
                    """<OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/"><Url type="application/atom+xml" template="${server.url("/search")}?q={searchTerms}"/></OpenSearchDescription>""",
                )
                else -> MockResponse().setBody(feedXml(server.url("/book.epub").toString()))
            }
        }
        val vm = newViewModel()
        vm.load(server.url("/opds").toString())
        awaitLoaded(vm)
        vm.search("two words")
        vm.state.first { it is CatalogUiState.Error }

        vm.retry()

        assertThat(awaitLoaded(vm).url).contains("/search?q=two+words")
        server.awaitRequest() // root
        assertThat(server.awaitRequest().path).isEqualTo("/search.xml")
        assertThat(server.awaitRequest().path).isEqualTo("/search.xml")
        assertThat(server.awaitRequest().requestUrl?.queryParameter("q")).isEqualTo("two words")
        assertThat(vm.back()).isTrue()
        assertThat(vm.back()).isFalse() // retry did not add the parent twice
    }

    /** The feed with a search link, and paging links when [more]. */
    private fun searchableFeed(more: Boolean = false): String {
        val links = "<link rel=\"search\" href=\"/search?q={searchTerms}\" type=\"application/atom+xml\"/>" +
            if (more) "<link rel=\"next\" href=\"/search?page=2\" type=\"application/atom+xml\"/>" else ""
        return feedXml(server.url("/book.epub").toString()).replaceFirst("<link rel=\"self\"", "$links<link rel=\"self\"")
    }

    @Test fun `back while a page loads stops it and returns to the page before`() = runTest {
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse {
                if (req.path == "/slow") release.await(10, TimeUnit.SECONDS)
                return MockResponse().setBody(feedXml(server.url("/book.epub").toString()))
            }
        }
        val vm = newViewModel()
        vm.load(server.url("/root").toString())
        val root = awaitLoaded(vm)
        try {
            vm.load(server.url("/slow").toString())
            assertThat(vm.state.value).isEqualTo(CatalogUiState.Loading(canGoBack = true))
            assertThat(vm.back()).isTrue()
        } finally {
            release.countDown()
        }
        vm.viewModelScope.coroutineContext[Job]?.children?.filter { it.isCancelled }?.forEach { it.join() }
        assertThat(vm.state.value).isEqualTo(root)
        assertThat(vm.back()).isFalse()
    }

    @Test fun `a failed refresh keeps the page and says why once`() = runTest {
        val vm = newViewModel()
        server.enqueue(MockResponse().setBody(feedXml(server.url("/book.epub").toString())))
        vm.load(server.url("/root").toString())
        val page = awaitLoaded(vm)
        server.enqueue(MockResponse().setResponseCode(503))

        vm.refresh()

        assertThat(vm.messages.first()).isEqualTo(uiText(R.string.onboarding_server_error_try_again_later, 503))
        vm.isRefreshing.first { !it }
        assertThat(vm.state.value).isEqualTo(page)
    }

    @Test fun `retrying a page of results that failed keeps its search words`() = runTest {
        val down = AtomicBoolean(true)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse =
                if (req.path == "/search?page=2" && down.get()) MockResponse().setResponseCode(503)
                else MockResponse().setBody(searchableFeed(more = req.path?.startsWith("/search") == true))
        }
        val vm = newViewModel()
        vm.load(server.url("/root").toString())
        awaitLoaded(vm)
        vm.search("two words")
        val results = awaitLoaded(vm)
        vm.load(checkNotNull(results.feed.nextHref))
        vm.state.first { it is CatalogUiState.Error }
        down.set(false)

        vm.retry()

        assertThat(awaitLoaded(vm).query).isEqualTo("two words")
        assertThat(vm.back()).isTrue()
        assertThat(vm.state.value).isEqualTo(results)
    }

    @Test fun `search words stay with their results, the next page and the way back`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse =
                MockResponse().setBody(searchableFeed(more = req.path?.startsWith("/search") == true))
        }
        val vm = newViewModel()
        vm.load(server.url("/root").toString())
        assertThat(awaitLoaded(vm).query).isEmpty()
        vm.search("two words")
        val results = awaitLoaded(vm)
        assertThat(results.query).isEqualTo("two words")
        vm.load(checkNotNull(results.feed.nextHref))
        val next = awaitLoaded(vm)
        assertThat(next.query).isEqualTo("two words")
        assertThat(next.visit).isNotEqualTo(results.visit)
        assertThat(vm.back()).isTrue()
        assertThat(vm.state.value).isEqualTo(results)
        vm.load(server.url("/section").toString())
        assertThat(awaitLoaded(vm).query).isEmpty()
    }

    // ---------- issue #101: reader-only accounts ----------

    /** Every library-mirror PUT that reached the server, in arrival order. */
    private val libraryPuts = CopyOnWriteArrayList<String>()

    private val libraryItemJson = """
        {"content_hash":"abc","title":"Test Book",
         "created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z"}
    """.trimIndent()

    /**
     * Serves the catalog feed at every path, the EPUB bytes at `/book.epub`,
     * and accepts the library-mirror PUT, recording it so a test can assert
     * whether the post-download hook fired at all.
     */
    private fun serveCatalogAndLibrary(epubBytes: ByteArray = validEpubBytes()) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse {
                return when (req.path?.substringBefore('?')) {
                    "/library/v1/items" -> {
                        libraryPuts += req.method.orEmpty()
                        MockResponse()
                            .setHeader("Content-Type", "application/json")
                            .setBody(libraryItemJson)
                    }
                    "/book.epub" -> MockResponse()
                        .setHeader("Content-Type", "application/epub+zip")
                        .setBody(Buffer().write(epubBytes))
                    else -> MockResponse()
                        .setHeader("Content-Type", "application/atom+xml")
                        .setBody(feedXml(server.url("/book.epub").toString()))
                }
            }
        }
    }

    /**
     * A real uploader pointed at the MockWebServer. [LibraryUploader] is final,
     * so the cheapest honest observation of "did the mirror push happen" is
     * whether the PUT arrived.
     */
    private fun libraryUploaderOn(scope: CoroutineScope) = LibraryUploader(scope) {
        libraryPuts += "POST"
        io.theficos.ereader.data.library.UploadResult(1, 1, false)
    }

    @Test fun `download from an opds catalog does not enqueue sync or a mirror push`() = runTest {
        serveCatalogAndLibrary()
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/api/opds/TEST-KEY").toString()))
        val uploaderScope = CoroutineScope(Dispatchers.IO)
        try {
            worker(libraryUploaderOn(uploaderScope)).fetch(queuedPublication()) { _, _ -> }

            assertThat(enqueueCount).isEqualTo(0)
            assertThat(libraryPuts).isEmpty()
        } finally {
            uploaderScope.cancel()
        }
    }

    @Test fun `a successful HTTP response containing HTML is rejected and removed from disk`() = runTest {
        serveCatalogAndLibrary("<html><body>Sign in</body></html>".toByteArray())
        credentialStore.useCatalog(AccountCredentials.OpdsOnly(server.url("/catalog").toString()))
        val failure = runCatching { worker().fetch(queuedPublication()) { _, _ -> } }.exceptionOrNull()
        assertThat(failure).isInstanceOf(InvalidDownloadedEpub::class.java)
        assertThat(docs.observeLibrary().first()).isEmpty()
        assertThat(booksDir.listFiles().orEmpty()).isEmpty()
        assertThat(enqueueCount).isEqualTo(0)
    }

    @Test fun `download from a calibre catalog still enqueues sync and a mirror push`() = runTest {
        serveCatalogAndLibrary()
        credentialStore.saveBasicAccount(server.url("/").toString().trimEnd('/'), "u", "p")
        val uploaderScope = CoroutineScope(Dispatchers.IO)
        try {
            worker(libraryUploaderOn(uploaderScope)).fetch(queuedPublication()) { _, _ -> }

            assertThat(enqueueCount).isEqualTo(1)
            assertThat(libraryPuts).isNotEmpty()
        } finally {
            uploaderScope.cancel()
        }
    }
}
