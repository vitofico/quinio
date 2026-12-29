package io.theficos.ereader.ui.stats

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.data.library.LibraryClient
import io.theficos.ereader.data.library.ReadingActivity
import io.theficos.ereader.data.library.ReadingActivityPage
import io.theficos.ereader.data.library.ReadingActivityUpload
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.data.local.db.ReadingSessionEntity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ReadingActivitySyncTest {
    @Test fun `sync opt in leaves guest history private until deliberate import and merges browser activity once`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = MockWebServer()
        val browser = ReadingActivity("browser", "book-2", "Web book", 2_000, -18000, 60, 500)
        val remote = ConcurrentHashMap(mapOf(browser.id to browser))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
                "GET" -> MockResponse().setBody(Json.encodeToString(
                    ReadingActivityPage.serializer(), ReadingActivityPage(0, remote.values.toList(), null),
                ))
                "PUT" -> {
                    val uploaded = Json.decodeFromString(ReadingActivityUpload.serializer(), request.body.readUtf8())
                    uploaded.sessions.forEach { remote[it.id] = it }
                    MockResponse().setResponseCode(204)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val owner = MutableStateFlow<String?>("reader")
            val account = MutableStateFlow<AccountCredentials?>(
                AccountCredentials.Basic(server.url("/").toString(), "reader", "pw"),
            )
            val repository = ReadingStatsRepository(
                db.readingSessionDao(), context.getSharedPreferences("recording-test", Context.MODE_PRIVATE), scope, owner,
            )
            val local = ReadingSessionEntity(
                bookKey = "book-1", title = "Phone book", author = null, startedAt = 1_000,
                endedAt = 121_000, utcOffsetSeconds = 3_600, activeSeconds = 120, progressionRead = .05, wordsRead = 900,
            )
            db.readingSessionDao().insert(local)
            val sync = ReadingActivitySync(
                repository, context.getSharedPreferences("activity-test", Context.MODE_PRIVATE),
                account, { it.subject }, { credentials -> LibraryClient({ credentials.baseUrl }, OkHttpClient()) }, scope,
            )
            withTimeout(10_000) {
                sync.state.first { it.owner == "reader" }
                assertThat(server.requestCount).isEqualTo(0)
                sync.setEnabled(true)
                sync.state.first { it.remote.any { row -> row.id == browser.id } && !it.failed }
                assertThat(remote.values.map { it.title }).containsExactly("Web book")
                assertThat(repository.unownedHistory()).hasSize(1)
                sync.setEnabled(false)
                repository.importHistory(repository.unownedHistory().map { it.id }, "reader")
                sync.setEnabled(true)
                val synced = sync.state.first { it.remote.any { row -> row.title == local.title } && !it.failed }
                assertThat(remote.values.map { it.title }).containsExactly("Web book", "Phone book")
                val uploaded = remote.values.single { it.title == local.title }
                assertThat(uploaded.startedAt).isEqualTo(local.startedAt)
                assertThat(uploaded.utcOffsetSeconds).isEqualTo(local.utcOffsetSeconds)
                val rows = repository.sessions.first()
                assertThat(rows.single().owner).isEqualTo("reader")
                assertThat(sync.merged(rows, synced.copy(remote = remote.values.toList())).map { it.title })
                    .containsExactly("Phone book", "Web book")

                account.value = AccountCredentials.Basic(server.url("/").toString(), "other", "pw")
                owner.value = "other"
                sync.state.first { it.owner == "other" }
                assertThat(sync.merged(repository.sessions.first(), sync.state.value)).isEmpty()
            }
        } finally {
            scope.cancel()
            server.shutdown()
            db.close()
        }
    }
    @Test fun `an unchanged history is confirmed, not downloaded again`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = MockWebServer()
        val asked = java.util.concurrent.LinkedBlockingQueue<String>()
        val browser = ReadingActivity("browser", "book-2", "Web book", 2_000, 0, 60, 500)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val known = request.requestUrl!!.queryParameter("known_revision")
                asked += known ?: "all"
                return MockResponse().setBody(Json.encodeToString(ReadingActivityPage.serializer(),
                    if (known == "7") ReadingActivityPage(0, emptyList(), null, revision = 7, unchanged = true)
                    else ReadingActivityPage(0, listOf(browser), null, revision = 7)))
            }
        }
        server.start()
        try {
            val account = MutableStateFlow<AccountCredentials?>(AccountCredentials.Basic(server.url("/").toString(), "unchanged", "pw"))
            val repository = ReadingStatsRepository(db.readingSessionDao(),
                context.getSharedPreferences("recording-unchanged", Context.MODE_PRIVATE), scope, MutableStateFlow("unchanged"))
            val prefs = context.getSharedPreferences("activity-unchanged", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("consent:unchanged", true).commit()
            val sync = ReadingActivitySync(repository, prefs, account, { it.subject },
                { credentials -> LibraryClient({ credentials.baseUrl }, OkHttpClient()) }, scope)
            withTimeout(10_000) {
                sync.state.first { it.remote.isNotEmpty() && !it.busy }
                asked.clear()
                sync.refresh()
                assertThat(asked.poll(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("7")
                val kept = sync.state.first { !it.busy }
                assertThat(kept.failed).isFalse()
                assertThat(kept.remote.map { it.id }).containsExactly("browser")
            }
        } finally {
            scope.cancel()
            server.shutdown()
            db.close()
        }
    }
    @Test fun `selective removal deletes only matching local owner records and never uploads them again`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java).build()
        db.openHelper.writableDatabase
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = MockWebServer()
        val prefs = context.getSharedPreferences("activity-selective-removal", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("device", "test-device").putBoolean("consent:reader", true).commit()
        val local = ReadingSessionEntity(bookKey = "hash", title = "Book", author = null, startedAt = 1000,
            endedAt = 2000, utcOffsetSeconds = 0, activeSeconds = 1, progressionRead = .1, wordsRead = null, owner = "reader")
        db.readingSessionDao().insert(local)
        db.readingSessionDao().insert(local.copy(owner = "other"))
        val row = db.readingSessionDao().forOwner("reader").single()
        val removedId = java.util.UUID.nameUUIDFromBytes("test-device:${row.id}:${row.startedAt}:${row.bookKey}".toByteArray(Charsets.UTF_8)).toString()
        var uploads = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "PUT") { uploads++; return MockResponse().setResponseCode(204) }
                assertThat(request.requestUrl?.queryParameter("changes")).isEqualTo("true")
                return MockResponse().setBody(Json.encodeToString(ReadingActivityPage.serializer(),
                    ReadingActivityPage(0, emptyList(), null, removed = listOf(removedId), revision = 1)))
            }
        }
        server.start()
        try {
            val account = MutableStateFlow<AccountCredentials?>(AccountCredentials.Basic(server.url("/").toString(), "reader", "pw"))
            val repository = ReadingStatsRepository(db.readingSessionDao(),
                context.getSharedPreferences("recording-selective-removal", Context.MODE_PRIVATE), scope, MutableStateFlow("reader"))
            val sync = ReadingActivitySync(repository, prefs, account, { it.subject },
                { credentials -> LibraryClient({ credentials.baseUrl }, OkHttpClient()) }, scope)
            withTimeout(10_000) { sync.state.first { it.owner == "reader" && it.enabled && !it.busy && !it.failed } }
            assertThat(db.readingSessionDao().forOwner("reader")).isEmpty()
            assertThat(db.readingSessionDao().forOwner("other")).hasSize(1)
            assertThat(uploads).isEqualTo(0)
        } finally { scope.cancel(); server.shutdown(); db.close() }
    }

    @Test fun `activity revision change during paging leaves local history pending`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java).build()
        db.openHelper.writableDatabase
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = MockWebServer()
        val prefs = context.getSharedPreferences("activity-revision-change", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean("consent:reader", true).commit()
        db.readingSessionDao().insert(ReadingSessionEntity(bookKey = "hash", title = "Book", author = null, startedAt = 1000,
            endedAt = 2000, utcOffsetSeconds = 0, activeSeconds = 1, progressionRead = .1, wordsRead = null, owner = "reader"))
        var uploads = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "PUT") { uploads++; return MockResponse().setResponseCode(204) }
                val first = request.requestUrl?.queryParameter("after") == null
                return MockResponse().setBody(Json.encodeToString(ReadingActivityPage.serializer(),
                    ReadingActivityPage(0, emptyList(), if (first) "next" else null, revision = if (first) 1 else 2)))
            }
        }
        server.start()
        try {
            val account = MutableStateFlow<AccountCredentials?>(AccountCredentials.Basic(server.url("/").toString(), "reader", "pw"))
            val repository = ReadingStatsRepository(db.readingSessionDao(),
                context.getSharedPreferences("recording-revision-change", Context.MODE_PRIVATE), scope, MutableStateFlow("reader"))
            val sync = ReadingActivitySync(repository, prefs, account, { it.subject },
                { credentials -> LibraryClient({ credentials.baseUrl }, OkHttpClient()) }, scope)
            withTimeout(10_000) { sync.state.first { it.owner == "reader" && it.failed } }
            assertThat(db.readingSessionDao().forOwner("reader")).hasSize(1)
            assertThat(uploads).isEqualTo(0)
        } finally { scope.cancel(); server.shutdown(); db.close() }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun clearIsBoundToConsentAndOwnerAndFailureIsVisibleInStatistics() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = MockWebServer()
        val release = CountDownLatch(1)
        val deletes = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "DELETE") {
                    deletes.incrementAndGet()
                    return MockResponse().setResponseCode(503)
                }
                check(release.await(10, TimeUnit.SECONDS))
                return MockResponse().setBody(Json.encodeToString(
                    ReadingActivityPage.serializer(), ReadingActivityPage(0, emptyList(), null),
                ))
            }
        }
        server.start()
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val reader = AccountCredentials.Basic(server.url("/").toString(), "reader", "pw")
            val accounts = MutableStateFlow<AccountCredentials?>(reader)
            val owner = MutableStateFlow<String?>("reader")
            val prefs = context.getSharedPreferences("clear-scope", Context.MODE_PRIVATE)
            prefs.edit().clear().putBoolean("consent:reader", true).commit()
            val repo = ReadingStatsRepository(
                db.readingSessionDao(), context.getSharedPreferences("stats-clear", Context.MODE_PRIVATE), scope, owner,
            )
            val sync = ReadingActivitySync(repo, prefs, accounts, { it.subject },
                { credentials -> LibraryClient({ credentials.baseUrl }, OkHttpClient()) }, scope)
            val vm = ReadingStatsViewModel(repo, { owner.value }, { error("unused") }, activitySync = sync)
            withTimeout(15_000) {
                assertThat(sync.state.value.enabled).isTrue()
                assertThat(vm.clearTarget.first()).isNull()
                release.countDown()
                val synced = checkNotNull(vm.clearTarget.first { it != null })
                assertThat(synced).isEqualTo(StatsClearTarget("reader", true))
                sync.setEnabled(false)
                val local = checkNotNull(vm.clearTarget.first { it != null })
                assertThat(local.synced).isFalse()
                assertThat(sync.clear(synced)).isFalse()
                sync.setEnabled(true)
                assertThat(sync.clear(local)).isFalse()
                accounts.value = reader.copy(username = "other")
                assertThat(vm.clearTarget.first()).isNull()
                assertThat(sync.clear(synced)).isFalse()
                assertThat(deletes.get()).isEqualTo(0)
                accounts.value = reader
                val confirmed = checkNotNull(vm.clearTarget.first { it?.synced == true })
                vm.clear(confirmed)
                vm.clearFailed.first { it }
                assertThat(deletes.get()).isEqualTo(1)
                vm.dismissClearError()
                assertThat(vm.clearFailed.value).isFalse()
            }
        } finally {
            release.countDown()
            scope.cancel()
            server.shutdown()
            db.close()
            Dispatchers.resetMain()
        }
    }
}
