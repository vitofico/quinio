package io.theficos.ereader.data.library.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.library.LibraryClient
import io.theficos.ereader.data.library.LibraryHttpException
import io.theficos.ereader.data.local.db.DocumentEntity
import io.theficos.ereader.data.local.db.EReaderDatabase
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LibraryMirrorSynchronizerTest {
    private lateinit var db: EReaderDatabase
    private lateinit var server: MockWebServer
    private lateinit var client: LibraryClient
    private var current = "A"
    private val settled = ApplicationProvider.getApplicationContext<android.app.Application>()
        .getSharedPreferences("library_mirror_test", android.content.Context.MODE_PRIVATE)
    private val posted = mutableListOf<String>()
    private val emptyShelf = """{"items":[],"server_time":"2026-01-01T00:00:00Z"}"""
    private fun summary(count: Int) = """{"received":$count,"processed":$count,"created":$count,"updated":0,"reactivated":0,"deleted":0,"skipped":0,"missing_deleted":0,"server_time":"2026-01-01T00:00:00Z"}"""
    private fun items(body: String) = Json.parseToJsonElement(body).jsonObject.getValue("items").jsonArray

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EReaderDatabase::class.java)
            .allowMainThreadQueries().build().also { it.openHelper.writableDatabase }
        server = MockWebServer().also { it.start() }
        client = LibraryClient({ server.url("/").toString() }, OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build())
    }
    @After fun cleanup() { settled.edit().clear().commit(); db.close(); server.shutdown() }
    private fun synchronizer() = LibraryMirrorSynchronizer(db.documentDao(), db.librarySyncStateDao(), settled) {
        val owner = current
        LibraryMirrorSession(owner, client, { current == owner }, sendCatalogIds = true)
    }
    private suspend fun seed(hash: String) = db.documentDao().insert(DocumentEntity(metadataId = "id:$hash", contentHash = hash,
        title = "Book", author = "One & Two", downloadUrl = "", localPath = "", coverPath = null, downloadedAt = 0))

    @Test fun `one structured edition conflict does not block the other 499 books and unchanged conflict is retained`() = runTest {
        repeat(500) { seed("h$it") }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") return MockResponse().setBody(emptyShelf)
                val body = request.body.readUtf8()
                posted += body
                val rows = items(body)
                return if (rows.any { it.jsonObject["identity_hash"]?.jsonPrimitive?.content == "h1" }) {
                    MockResponse().setResponseCode(409).setBody("""{"detail":{"error":"metadata_id_conflict","incoming_identity_hash":"h1"}}""")
                } else MockResponse().setBody(summary(rows.size))
            }
        }
        val sync = synchronizer()
        val first = sync.runOnce()
        assertThat(first.succeeded).isEqualTo(499)
        assertThat(posted.map { items(it).size }).containsExactly(500, 499).inOrder()
        assertThat(db.librarySyncStateDao().find("A", "h1")?.conflictFingerprint).isNotNull()
        posted.clear()
        sync.runOnce()
        assertThat(posted).hasSize(1)
        assertThat(items(posted.single()).size).isEqualTo(499)
    }

    @Test fun `web tombstone keeps the downloaded copy local until deliberate readd`() = runTest {
        val id = seed("hash")
        var deleted = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") return MockResponse().setBody(if (!deleted) emptyShelf else
                    """{"items":[{"content_hash":"hash","title":"Book","created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z","deleted_at":"2026-01-01T00:00:00Z"}],"server_time":"2026-01-01T00:00:00Z"}""")
                posted += request.body.readUtf8()
                deleted = false
                return MockResponse().setBody(summary(1))
            }
        }
        val sync = synchronizer()
        sync.runOnce()
        assertThat(posted).isEmpty()
        assertThat(db.documentDao().findById(id)).isNotNull()
        assertThat(db.librarySyncStateDao().find("A", "hash")?.removed).isTrue()
        db.librarySyncStateDao().requestReadd("A", "hash")
        sync.runOnce()
        assertThat(items(posted.single()).single().jsonObject["allow_reactivate"]?.jsonPrimitive?.content).isEqualTo("true")
        assertThat(db.librarySyncStateDao().find("A", "hash")?.removed).isFalse()
        assertThat(db.librarySyncStateDao().find("A", "hash")?.readdPending).isFalse()
    }

    @Test fun `legacy server extra field refusal falls back without repeatedly submitting the guard`() = runTest {
        seed("hash")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") return MockResponse().setBody(emptyShelf)
                val body = request.body.readUtf8()
                posted += body
                return if (body.contains("allow_reactivate")) MockResponse().setResponseCode(422).setBody(
                    """{"detail":[{"type":"extra_forbidden","loc":["body","items",0,"allow_reactivate"]}]}""")
                else MockResponse().setBody(summary(1))
            }
        }
        assertThat(synchronizer().runOnce().succeeded).isEqualTo(1)
        assertThat(posted).hasSize(2)
        assertThat(posted.last()).doesNotContain("allow_reactivate")
    }

    @Test fun `proxy size limit is split while unrelated conflicts are surfaced`() = runTest {
        repeat(4) { seed("h$it") }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") return MockResponse().setBody(emptyShelf)
                val body = request.body.readUtf8()
                posted += body
                return if (items(body).size > 2) MockResponse().setResponseCode(413)
                    else MockResponse().setBody(summary(items(body).size))
            }
        }
        assertThat(synchronizer().runOnce().succeeded).isEqualTo(4)
        assertThat(posted.map { items(it).size }).containsExactly(4, 2, 2).inOrder()
    }

    @Test fun `switch while loading shelf never publishes under the next account`() = runTest {
        seed("hash")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                current = "B"
                return MockResponse().setBody(emptyShelf)
            }
        }
        try {
            synchronizer().runOnce()
            throw AssertionError("Expected cancellation")
        } catch (_: CancellationException) { }
        assertThat(server.requestCount).isEqualTo(1)
        assertThat(db.librarySyncStateDao().forOwner("B")).isEmpty()
    }
    @Test fun `passive acknowledgement cannot clear a readd requested while upload is in flight`() = runTest {
        seed("hash")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") return MockResponse().setBody(emptyShelf)
                kotlinx.coroutines.runBlocking { db.librarySyncStateDao().requestReadd("A", "hash") }
                return MockResponse().setBody(summary(1))
            }
        }
        synchronizer().runOnce()
        assertThat(db.librarySyncStateDao().find("A", "hash")?.readdPending).isTrue()
    }

    @Test fun `a reactivated remote item clears the device only label without requesting reactivation`() = runTest {
        seed("hash")
        db.librarySyncStateDao().markRemoved("A", "hash")
        server.enqueue(MockResponse().setBody(
            """{"items":[{"content_hash":"hash","title":"Book","created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-02T00:00:00Z"}],"server_time":"2026-01-02T00:00:00Z"}"""))
        server.enqueue(MockResponse().setBody(summary(1)))
        synchronizer().runOnce()
        assertThat(db.librarySyncStateDao().find("A", "hash")?.removed).isFalse()
        server.takeRequest(5, TimeUnit.SECONDS)
        assertThat(server.takeRequest(5, TimeUnit.SECONDS)?.body?.readUtf8()).contains("\"allow_reactivate\":false")
    }

    @Test fun `concurrent triggers share a pass with one follow up for inserts after the snapshot`() = runTest {
        seed("initial")
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") return MockResponse().setBody(emptyShelf)
                val body = request.body.readUtf8()
                posted += body
                if (posted.size == 1) {
                    entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                }
                return MockResponse().setBody(summary(items(body).size))
            }
        }
        val mirror = synchronizer()
        val startup = async { mirror.runOnce() }
        entered.await()
        val calls = (1..10).map {
            seed("late-$it")
            async(start = CoroutineStart.UNDISPATCHED) { mirror.runOnce() }
        }
        release.countDown()
        startup.await()
        calls.forEach { it.await() }
        assertThat(posted.map { items(it).size }).containsExactly(1, 11).inOrder()
    }

    /** A shelf whose revision is [revision]; null is a server that predates revisions. */
    private fun shelf(gets: MutableList<String?>, revision: () -> String?) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.method != "GET") {
                val body = request.body.readUtf8()
                posted += body
                return MockResponse().setBody(summary(items(body).size))
            }
            val known = request.requestUrl!!.queryParameter("known_revision")
            gets += known
            val now = revision() ?: return MockResponse().setBody(emptyShelf)
            return MockResponse().setBody(
                """{"items":[],"server_time":"2026-01-01T00:00:00Z","revision":"$now","unchanged":${known == now}}""")
        }
    }

    @Test fun `an unchanged shelf costs one short request until either side changes`() = runTest {
        repeat(3) { seed("h$it") }
        val gets = mutableListOf<String?>()
        var revision = "a".repeat(64)
        server.dispatcher = shelf(gets) { revision }
        synchronizer().runOnce()
        assertThat(posted).hasSize(1)

        // A new process: only the stored agreement carries over.
        assertThat(synchronizer().runOnce().succeeded).isEqualTo(0)
        assertThat(gets).containsExactly("start", revision).inOrder()
        assertThat(posted).hasSize(1)

        seed("new")
        synchronizer().runOnce()
        assertThat(gets.last()).isEqualTo("start")
        assertThat(items(posted.last())).hasSize(4)

        revision = "b".repeat(64)
        synchronizer().runOnce()
        assertThat(posted).hasSize(3)

        db.librarySyncStateDao().requestReadd("A", "h1")
        synchronizer().runOnce()
        assertThat(gets.last()).isEqualTo("start")
        assertThat(posted).hasSize(4)
        assertThat(db.librarySyncStateDao().find("A", "h1")?.readdPending).isFalse()
    }

    @Test fun `a server without revisions still gets the complete pass every time`() = runTest {
        seed("hash")
        val gets = mutableListOf<String?>()
        server.dispatcher = shelf(gets) { null }
        repeat(2) { synchronizer().runOnce() }
        assertThat(gets).containsExactly("start", "start")
        assertThat(posted).hasSize(2)
    }

    @Test fun `one account's agreement never shortens another's pass`() = runTest {
        seed("hash")
        val gets = mutableListOf<String?>()
        server.dispatcher = shelf(gets) { "a".repeat(64) }
        synchronizer().runOnce()
        current = "B"
        synchronizer().runOnce()
        assertThat(gets).containsExactly("start", "start")
        assertThat(posted).hasSize(2)
    }

    @Test fun `acknowledging a known book writes nothing`() = runTest {
        val dao = db.librarySyncStateDao()
        fun changes() = db.openHelper.writableDatabase.query("SELECT total_changes()").use { it.moveToFirst(); it.getLong(0) }
        dao.acknowledge("A", "hash", null)
        val state = dao.find("A", "hash")
        val before = changes()
        dao.acknowledge("A", "hash", state)
        assertThat(changes()).isEqualTo(before)
        dao.markRemoved("A", "hash")
        assertThat(changes()).isGreaterThan(before)
        val removed = changes()
        dao.markRemoved("A", "hash")
        assertThat(changes()).isEqualTo(removed)
    }

    /** What the server stores of an uploaded entry. */
    private fun row(entry: JsonElement, deletedAt: String? = null) = buildJsonObject {
        entry.jsonObject.forEach { (key, value) ->
            if (key == "identity_hash") put("content_hash", value)
            else if (key !in setOf("allow_reactivate", "last_seen_at", "status")) put(key, value)
        }
        put("created_at", "2026-01-01T00:00:00Z")
        put("updated_at", "2026-01-01T00:00:00Z")
        put("deleted_at", deletedAt)
    }

    @Test fun `only books the server does not hold as they are now are uploaded`() = runTest {
        val id = seed("h0")
        repeat(2) { seed("h${it + 1}") }
        val stored = linkedMapOf<String, JsonObject>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") return MockResponse().setBody("""{"items":${JsonArray(stored.values.toList())},"server_time":"2026-01-01T00:00:00Z"}""")
                val body = request.body.readUtf8()
                posted += body
                for (entry in items(body)) stored[entry.jsonObject.getValue("identity_hash").jsonPrimitive.content] = row(entry)
                return MockResponse().setBody(summary(items(body).size))
            }
        }
        fun lastPosted() = items(posted.last()).map { it.jsonObject.getValue("identity_hash").jsonPrimitive.content }
        val sync = synchronizer()
        assertThat(sync.runOnce().succeeded).isEqualTo(3)
        assertThat(sync.runOnce().attempted).isEqualTo(0)
        assertThat(posted).hasSize(1)

        db.documentDao().update(checkNotNull(db.documentDao().findById(id)).copy(title = "Renamed"))
        sync.runOnce()
        assertThat(posted).hasSize(2)
        assertThat(lastPosted()).containsExactly("h0")

        stored["h1"] = row(items(posted.first())[1], deletedAt = "2026-01-02T00:00:00Z")
        sync.runOnce()
        assertThat(posted).hasSize(2)
        db.librarySyncStateDao().requestReadd("A", "h1")
        sync.runOnce()
        assertThat(lastPosted()).containsExactly("h1")
        assertThat(db.librarySyncStateDao().find("A", "h1")?.readdPending).isFalse()
    }
}
