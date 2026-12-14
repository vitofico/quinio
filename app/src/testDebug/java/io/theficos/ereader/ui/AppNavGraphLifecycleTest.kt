package io.theficos.ereader.ui

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.di.AppContainer
import io.theficos.ereader.ui.catalog.FakeAndroidKeyStore
import io.theficos.ereader.ui.onboarding.ConnectServerViewModel
import io.theficos.ereader.ui.settings.WHATS_NEW_LATEST_ENTRY_ID
import io.theficos.ereader.ui.settings.WhatsNewPreferencesStore
import io.theficos.ereader.ui.theme.AppTheme
import io.theficos.quire.R
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class AppNavGraphLifecycleTest {
    @get:Rule val composeRule = createComposeRule()
    private lateinit var container: AppContainer
    private var server: MockWebServer? = null
    private lateinit var workManager: WorkManager

    @Before fun setUp() {
        // Plain Application keeps process startup jobs out of this navigation test;
        // the library's ambient sync still needs an initialized scheduler.
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        workManager = try {
            WorkManager.getInstance(context)
        } catch (_: IllegalStateException) {
            WorkManager.initialize(context, Configuration.Builder().build())
            WorkManager.getInstance(context)
        }
    }

    @After fun tearDown() {
        try {
            if (::workManager.isInitialized) workManager.cancelAllWork().result.get(10, TimeUnit.SECONDS)
        } finally {
            if (::container.isInitialized) container.libraryUploaderScope.cancel()
            server?.shutdown()
        }
    }

    @Test fun `connection model survives a covered destination and clears when popped`() {
        FakeAndroidKeyStore.setup()
        container = AppContainer(ApplicationProvider.getApplicationContext()).also {
            it.credentialStore.clear()
            it.welcomePreferencesStore.reset()
        }
        lateinit var nav: NavHostController
        composeRule.setContent {
            nav = rememberNavController()
            AppNavGraph(container, AppTheme(), nav)
        }
        composeRule.runOnIdle { nav.navigate("connect-server") }
        composeRule.waitForIdle()
        lateinit var model: ConnectServerViewModel
        composeRule.runOnIdle {
            model = ViewModelProvider(nav.getBackStackEntry("connect-server"))[ConnectServerViewModel::class.java]
            nav.navigate("cloud-coming-soon")
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { nav.popBackStack() }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertThat(ViewModelProvider(nav.getBackStackEntry("connect-server"))[ConnectServerViewModel::class.java])
                .isSameInstanceAs(model)
            assertThat(model.viewModelScope.coroutineContext[Job]?.isActive).isTrue()
            nav.popBackStack()
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertThat(model.viewModelScope.coroutineContext[Job]?.isActive).isFalse()
        }
    }
    @Test fun `offline welcome exposes import and stays completed on a fresh navigation graph`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        FakeAndroidKeyStore.setup()
        container = AppContainer(context).also {
            it.credentialStore.clear()
            it.welcomePreferencesStore.reset()
        }
        val launch = mutableIntStateOf(0)
        lateinit var nav: NavHostController
        composeRule.setContent {
            key(launch.intValue) {
                nav = rememberNavController()
                AppNavGraph(container, AppTheme(), nav)
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.common_skip_use_offline_only)).performClick()
        repeat(2) { attempt ->
            if (attempt == 1) composeRule.runOnIdle { launch.intValue++ }
            composeRule.waitForIdle()
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodes(hasText(context.getString(R.string.common_import_epub)))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.runOnIdle {
                assertThat(nav.currentDestination?.route).isEqualTo("home")
                assertThat(nav.previousBackStackEntry).isNull()
                assertThat(container.welcomePreferencesStore.isCompleted()).isTrue()
                assertThat(container.credentialStore.getAccount()).isNull()
                assertThat(container.credentialStore.catalogSession()).isNull()
            }
        }
    }

    @Test fun `successful reauthentication from a cold home removes the completed connection and old home`() {
        assertSuccessfulConnectionReplacesBackStack(startAtHome = true)
    }

    @Test fun `successful first connection removes welcome and the completed connection`() {
        assertSuccessfulConnectionReplacesBackStack(startAtHome = false)
    }

    @Test fun `opening Whats new clears the settings dot and records the latest entry`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        FakeAndroidKeyStore.setup()
        container = AppContainer(context).also {
            it.credentialStore.clear()
            it.welcomePreferencesStore.markCompleted()
            it.whatsNewPreferencesStore.markSeen("artwork-choices")
        }
        composeRule.setContent { AppNavGraph(container, AppTheme()) }

        val settings = context.getString(R.string.common_settings)
        val whatsNew = context.getString(R.string.whats_new_title)
        val unread = SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            context.getString(R.string.whats_new_unread),
        )
        composeRule.onNodeWithText(settings).performClick()
        composeRule.onNodeWithText(whatsNew).assert(unread).performClick()
        assertThat(WHATS_NEW_LATEST_ENTRY_ID).isNotEqualTo("artwork-choices")
        composeRule.onNodeWithText(context.getString(R.string.whats_new_explore_title)).assertExists()
        composeRule.onNodeWithText(context.getString(
            R.string.whats_new_explore_description,
            context.getString(R.string.common_more),
            context.getString(R.string.reader_navigate),
            context.getString(R.string.reader_map),
            context.getString(R.string.reader_past),
        )).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.whats_new_passages_title)).assertExists()
        composeRule.onNodeWithText(context.getString(
            R.string.whats_new_passages_description,
            context.getString(R.string.common_library_2),
            context.getString(R.string.common_more),
            context.getString(R.string.reader_notebook),
            context.getString(R.string.edition_review),
        )).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.whats_new_recovery_title)).assertExists()
        composeRule.onNodeWithText(context.getString(
            R.string.whats_new_recovery_description,
            context.getString(R.string.common_catalog),
            context.getString(R.string.queue_ui_title),
            context.getString(R.string.queue_ui_options),
            context.getString(R.string.plan_check),
            context.getString(R.string.common_settings),
            context.getString(R.string.common_sync),
            context.getString(R.string.library_restore_in_progress_books),
        )).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.whats_new_artwork_title)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.whats_new_reading_pause_title)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.whats_new_highlights_title)).assertExists()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_back)).performClick()
        composeRule.onNodeWithText(whatsNew).assert(!unread)
        assertThat(WhatsNewPreferencesStore(context).lastSeenEntryId.value).isEqualTo(WHATS_NEW_LATEST_ENTRY_ID)
    }

    private fun assertSuccessfulConnectionReplacesBackStack(startAtHome: Boolean) {
        val loginServer = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/auth/v1/login" -> MockResponse().setBody(
                        """{"token":"new-token","expires_at":"2099-01-01T00:00:00Z"}""",
                    )
                    "/opds" -> MockResponse().setBody(
                        """<feed xmlns="http://www.w3.org/2005/Atom"><id>urn:test</id><title>Catalog</title><updated>2026-10-28T00:00:00Z</updated></feed>""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
            start()
        }
        server = loginServer
        val baseUrl = loginServer.url("/").toString().trimEnd('/')
        FakeAndroidKeyStore.setup()
        container = AppContainer(ApplicationProvider.getApplicationContext()).also {
            it.credentialStore.clear()
            it.welcomePreferencesStore.reset()
            if (startAtHome) {
                it.credentialStore.saveBearerAccount(baseUrl, "reader@example.com", "old-token", null)
                it.welcomePreferencesStore.markCompleted()
            }
        }
        lateinit var nav: NavHostController
        composeRule.setContent {
            nav = rememberNavController()
            AppNavGraph(container, AppTheme(), nav)
        }
        var originalHomeId: String? = null
        composeRule.runOnIdle {
            if (startAtHome) {
                originalHomeId = nav.getBackStackEntry("home").id
                container.credentialStore.notifyUnauthorized()
            } else {
                nav.navigate("connect-server")
            }
        }
        val connectionRoute = if (startAtHome) "quire-sign-in" else "connect-server"
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.runOnIdle { nav.currentDestination?.route == connectionRoute }
        }
        lateinit var connection: ConnectServerViewModel
        composeRule.runOnIdle {
            connection = ViewModelProvider(nav.getBackStackEntry(connectionRoute))[ConnectServerViewModel::class.java]
            connection.verifyAndSaveBearer(baseUrl, "reader@example.com", "password")
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.runOnIdle {
                val state = connection.state.value
                check(state !is ConnectServerViewModel.UiState.VerificationFailed) { "Login failed: $state" }
                nav.currentDestination?.route == "home"
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertThat(nav.previousBackStackEntry).isNull()
            if (startAtHome) assertThat(nav.getBackStackEntry("home").id).isNotEqualTo(originalHomeId)
            assertThat(connection.viewModelScope.coroutineContext[Job]?.isActive).isFalse()
            assertThat(container.welcomePreferencesStore.isCompleted()).isTrue()
            assertThat(container.credentialStore.needsReauth.value).isFalse()
        }
    }
}
