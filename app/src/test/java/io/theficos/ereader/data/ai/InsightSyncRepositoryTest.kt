package io.theficos.ereader.data.ai

import io.theficos.ereader.data.local.db.InsightEntity
import io.theficos.ereader.testing.awaitRequest
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.local.db.SyncStateDao
import io.theficos.ereader.data.local.db.SyncStateEntity
import io.theficos.ereader.data.local.db.insightSyncKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * PR-η: [InsightSyncRepository] orchestrates the bulk sync. Tests cover
 * tuple-cursor walking, gating on opt-in, single-flight mutex, and
 * debounce/coalescing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InsightSyncRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var client: AiClient
    private lateinit var dao: FakeInsightDao
    private lateinit var aiRepo: AiRepository

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        client = AiClient(
            baseUrlProvider = { server.url("").toString().trimEnd('/') },
            http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build(),
            language = { "en" },
        )
        dao = FakeInsightDao()
        aiRepo = AiRepository(client = client, insightDao = dao, clock = { 1_000L }, appLanguage = { "en" })
    }

    @After fun tearDown() {
        runCatching { server.shutdown() }
    }

    private suspend fun bootstrap(aiEnabled: Boolean = true) {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"configured":true,"model_id":"m","prompt_version":"4","sources_enabled":[],"daily_budget":0,"regen_daily_limit":0}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ai_enabled":$aiEnabled,"style":{"tone":"neutral","language":"auto"}}"""
            )
        )
        aiRepo.refresh()
        server.awaitRequest(); server.awaitRequest()
    }

    private fun syncItem(id: Long, generatedAt: String, identityKey: String = "m$id"): String =
        """
        {
          "id": $id,
          "identity": {"metadata_id": "$identityKey", "content_hash": "h$id"},
          "payload": {"schema_version": 4},
          "sources": [],
          "model_id": "m",
          "prompt_version": "4",
          "schema_version": 4,
          "tone": "neutral",
          "language": "auto",
          "generated_at": "$generatedAt"
        }
        """.trimIndent()

    @Test fun `syncNow walks tuple cursor across pages`() = runTest {
        bootstrap()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val sync = InsightSyncRepository(
            client = client, dao = dao, aiRepo = aiRepo,
            scope = scope, clock = { 2_000L },
        )
        // page1: 2 items, cursor → next
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{
              "items":[${syncItem(1, "2026-05-01T00:00:00Z")},${syncItem(2, "2026-05-02T00:00:00Z")}],
              "server_time":"2026-05-19T00:00:00Z",
              "next_cursor":{"generated_at":"2026-05-02T00:00:00Z","id":2}
            }"""
        ))
        // page2: 1 item, next_cursor=null
        server.enqueue(MockResponse().setResponseCode(200).setBody(
            """{
              "items":[${syncItem(3, "2026-05-03T00:00:00Z")}],
              "server_time":"2026-05-19T00:00:00Z",
              "next_cursor":null
            }"""
        ))

        val result = sync.syncNow()
        assertThat(result).isInstanceOf(InsightSyncRepository.SyncResult.Synced::class.java)
        val synced = result as InsightSyncRepository.SyncResult.Synced
        assertThat(synced.pages).isEqualTo(2)
        assertThat(synced.items).isEqualTo(3)
        assertThat(dao.count()).isEqualTo(3)
        // The second call carried the cursor from page1.
        val req1 = server.awaitRequest()
        val req2 = server.awaitRequest()
        assertThat(req1.requestUrl?.queryParameter("since_ts")).isNull()
        assertThat(req2.requestUrl?.queryParameter("since_ts")).isEqualTo("2026-05-02T00:00:00Z")
        assertThat(req2.requestUrl?.queryParameter("since_id")).isEqualTo("2")
    }

    @Test fun `syncNow skips when ai_enabled is false`() = runTest {
        bootstrap(aiEnabled = false)
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val sync = InsightSyncRepository(client, dao, aiRepo, scope = scope)
        val result = sync.syncNow()
        assertThat(result).isInstanceOf(InsightSyncRepository.SyncResult.Skipped::class.java)
        assertThat((result as InsightSyncRepository.SyncResult.Skipped).reason).isEqualTo("not_enabled")
        // No new network request.
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test fun `syncNow returns Failed on network error`() = runTest {
        bootstrap()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val sync = InsightSyncRepository(client, dao, aiRepo, scope = scope)
        server.shutdown()
        val result = sync.syncNow()
        assertThat(result).isInstanceOf(InsightSyncRepository.SyncResult.Failed::class.java)
    }

    @Test fun `requestSync coalesces multiple calls in the debounce window`() = runTest {
        bootstrap()
        val sync = InsightSyncRepository(
            client, dao, aiRepo,
            scope = this,
            debounceMs = 500L,
        )
        repeat(5) {
            server.enqueue(MockResponse().setBody(
                """{"items":[],"server_time":"2026-05-19T00:00:00Z","next_cursor":null}""",
            ))
        }
        val before = server.requestCount
        val job = checkNotNull(coroutineContext[Job])
        repeat(5) { sync.requestSync("burst-$it") }
        val scheduled = job.children.toList()

        advanceTimeBy(499L)
        runCurrent()
        assertThat(server.requestCount).isEqualTo(before)
        advanceTimeBy(1L)
        runCurrent()
        scheduled.joinAll()

        assertThat(server.requestCount).isEqualTo(before + 1)
        assertThat(server.awaitRequest().path).contains("/ai/v1/insights/sync")
    }

    @Test fun `a sync that finds nothing new still counts, a failed one does not`() = runTest {
        bootstrap()
        val times = mutableMapOf<String, Long>()
        val syncState = FakeSyncState(times)
        val sync = InsightSyncRepository(client, dao, aiRepo, scope = this, clock = { 7_000L },
            syncState = syncState, syncStateKey = { insightSyncKey("alice") })
        server.enqueue(MockResponse().setResponseCode(503))
        sync.syncNow()
        assertThat(times).isEmpty()
        server.enqueue(MockResponse().setBody("""{"items":[],"server_time":"2026-05-19T00:00:00Z","next_cursor":null}"""))
        sync.syncNow()
        assertThat(times).containsExactly(insightSyncKey("alice"), 7_000L)
    }

    @Test fun `a sync starts after what this account last received, whatever is stored here`() = runTest {
        bootstrap()
        var account = "alice"
        val sync = InsightSyncRepository(client, dao, aiRepo, scope = this,
            syncState = FakeSyncState(mutableMapOf()), syncStateKey = { insightSyncKey(account) })
        suspend fun startOf(vararg items: String): Pair<String?, String?> {
            server.enqueue(MockResponse().setBody(
                """{"items":[${items.joinToString(",")}],"server_time":"2026-05-19T00:00:00Z","next_cursor":null}"""))
            assertThat(sync.syncNow()).isInstanceOf(InsightSyncRepository.SyncResult.Synced::class.java)
            val url = checkNotNull(server.awaitRequest().requestUrl)
            return url.queryParameter("since_ts") to url.queryParameter("since_id")
        }
        // Opened on this device, so no sync delivered it.
        dao.upsert(InsightEntity("opened", "opened", "o", "m", "4", "neutral", "auto", "{}", "[]", 4,
            serverId = 0, generatedAt = 1_800_000_000_000L, syncedAt = 1_000L))

        assertThat(startOf(syncItem(5, "2026-05-05T00:00:00.123456+00:00"))).isEqualTo(null to null)
        assertThat(startOf()).isEqualTo("2026-05-05T00:00:00.123456Z" to "5")

        account = "bob"
        assertThat(startOf()).isEqualTo(null to null)
        account = "alice"
        assertThat(startOf()).isEqualTo("2026-05-05T00:00:00.123456Z" to "5")
    }

    private class FakeSyncState(private val values: MutableMap<String, Long>) : SyncStateDao {
        override suspend fun lastPulled(tableName: String) = values[tableName]
        override fun observeLastPulled(tableName: String) = flowOf(values[tableName])
        override suspend fun clear(key: String) { values -= key }
        override suspend fun set(state: SyncStateEntity) { values[state.tableName] = state.lastPulledAt }
        override suspend fun clearAll() = values.clear()
    }
}
