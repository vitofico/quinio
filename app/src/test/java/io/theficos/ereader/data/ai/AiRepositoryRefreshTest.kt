package io.theficos.ereader.data.ai

import io.theficos.ereader.testing.awaitRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * PR-γ — verifies `AiRepository.refreshProfile()` runs the preflight
 * collaborators BEFORE calling the network, and that preflight failures are
 * swallowed (best-effort per corrections.md PR-γ Required #6).
 */
class AiRepositoryRefreshTest {

    private lateinit var server: MockWebServer
    private lateinit var client: AiClient
    private lateinit var insightDao: FakeInsightDao

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        client = AiClient(
            baseUrlProvider = { server.url("").toString().trimEnd('/') },
            http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build(),
            language = { "en" },
        )
        insightDao = FakeInsightDao()
    }

    @After fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test fun `refreshProfile invokes preflight then network in order`() = runBlocking {
        val order = CopyOnWriteArrayList<String>()
        val repo = AiRepository(
            client = client,
            insightDao = insightDao,
            syncRunner = { order.add("sync"); true },
            libraryRunner = { order.add("library"); true },
            appLanguage = { "en" },
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                order += "${request.method} ${request.requestUrl?.encodedPath}"
                return MockResponse().setBody(PROFILE_BODY)
            }
        }

        repo.refreshProfile()

        assertThat(order).containsExactly("sync", "library", "POST /ai/v1/profile/refresh").inOrder()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `a server that fails at sign-in is asked again while online`() = runTest {
        var asked = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                // At once, on finding the network, and after the first wait.
                request.path == "/ai/v1/config" && ++asked < 3 -> MockResponse().setResponseCode(503)
                request.path == "/ai/v1/config" -> MockResponse().setBody("""{"configured":true}""")
                else -> MockResponse().setBody("""{"ai_enabled":true}""")
            }
        }
        val repo = AiRepository(client = client, insightDao = insightDao, appLanguage = { "en" })

        repo.load(flowOf(true))

        assertThat(repo.config.value).isNotNull()
        assertThat(asked).isEqualTo(3)
        assertThat(currentTime).isEqualTo(30_000)
    }

    @Test fun `a config the server did not give is reported until it answers or the account changes`() = runTest {
        var up = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (up) MockResponse().setBody("""{"configured":false,"ai_enabled":false}""") else MockResponse().setResponseCode(503)
        }
        val repo = AiRepository(client = client, insightDao = insightDao, appLanguage = { "en" })
        assertThat(repo.configFailed.value).isFalse()
        repo.refresh()
        assertThat(repo.configFailed.value).isTrue()
        repo.forget()
        assertThat(repo.configFailed.value).isFalse()
        repo.refresh()
        up = true
        repo.refresh()
        assertThat(repo.configFailed.value).isFalse()
        assertThat(repo.config.value?.configured).isFalse()
        // A known config stays in use when a later refresh fails.
        up = false
        repo.refresh()
        assertThat(repo.configFailed.value).isFalse()
    }

    @Test fun `refreshProfile fires network even when preflight throws`() = runBlocking {
        val repo = AiRepository(
            client = client,
            insightDao = insightDao,
            syncRunner = { throw RuntimeException("transient-sync") },
            libraryRunner = { throw RuntimeException("transient-library") },
            appLanguage = { "en" },
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(PROFILE_BODY))
        var outcome: PreflightOutcome? = null
        val resp = repo.refreshProfile(onPreflightDone = { outcome = it })
        assertThat(resp.modelId).isEqualTo("test-model")
        assertThat(outcome).isNotNull()
        assertThat(outcome!!.progressSyncOk).isFalse()
        assertThat(outcome!!.libraryUploadOk).isFalse()
        assertThat(outcome!!.anyFailed).isTrue()
    }

    @Test fun `partial library preflight reports failure while profile refresh completes`() = runBlocking {
        val repo = AiRepository(
            client = client,
            insightDao = insightDao,
            syncRunner = { true },
            libraryRunner = { false },
            appLanguage = { "en" },
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(PROFILE_BODY))
        var outcome: PreflightOutcome? = null
        val response = repo.refreshProfile(onPreflightDone = { outcome = it })
        assertThat(response.modelId).isEqualTo("test-model")
        assertThat(outcome!!.progressSyncOk).isTrue()
        assertThat(outcome!!.libraryUploadOk).isFalse()
        assertThat(outcome!!.anyFailed).isTrue()
    }

    @Test fun `refreshProfile fires network when preflight runners are null`() = runBlocking {
        val repo = AiRepository(
            client = client,
            insightDao = insightDao,
            appLanguage = { "en" },
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(PROFILE_BODY))
        val resp = repo.refreshProfile()
        assertThat(resp.modelId).isEqualTo("test-model")
    }

    @Test fun `deleteProfile sends DELETE returns Unit on 204`() = runBlocking {
        val repo = AiRepository(client = client, insightDao = insightDao, appLanguage = { "en" })
        server.enqueue(MockResponse().setResponseCode(204))
        repo.deleteProfile()
        val req = server.awaitRequest()
        assertThat(req.method).isEqualTo("DELETE")
        assertThat(req.path).isEqualTo("/ai/v1/profile")
    }

    private companion object {
        const val PROFILE_BODY = """
            {
                "payload": {
                    "schema_version": 1,
                    "stats": {
                        "total_books": 1,
                        "finished_count": 0,
                        "in_progress_count": 0,
                        "abandoned_count": 0
                    },
                    "in_library_recommendations": [],
                    "discovery_recommendations": []
                },
                "schema_version": 1,
                "model_id": "test-model",
                "prompt_version": "1",
                "generated_at": "2026-05-20T10:00:00Z"
            }
        """
    }
}
