package io.theficos.ereader.ui.settings

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.auth.CalibreCredentialStore
import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.data.opds.CatalogSyncClient
import io.theficos.ereader.data.opds.CatalogSyncRepository
import io.theficos.ereader.ui.catalog.FakeAndroidKeyStore
import io.theficos.quire.R
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class CatalogsSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = MockWebServer()
    private lateinit var store: CalibreCredentialStore
    private lateinit var repository: CatalogSyncRepository
    private lateinit var viewModel: CatalogsViewModel

    @Before fun setUp() {
        FakeAndroidKeyStore.setup()
        server.start()
        store = CalibreCredentialStore(context).apply { clear() }
        repository = CatalogSyncRepository(
            store, CatalogSyncClient({ (store.getAccount() as? AccountCredentials.Bearer)?.baseUrl }, OkHttpClient()),
        ) { _, _ -> }
    }

    @After fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        server.shutdown()
        store.clear()
    }

    private fun text(id: Int) = context.getString(id)

    @Test fun `half a login is explained instead of a dead Save button`() {
        viewModel = CatalogsViewModel(store, repository).apply { add() }
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { CatalogsSettings(viewModel) } }
        compose.onNodeWithText(text(R.string.common_save)).assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.catalogs_address)).performTextInput(server.url("/feed").toString())
        compose.onNodeWithText(text(R.string.common_username_optional)).performTextInput("alice")
        compose.onNodeWithText(text(R.string.common_save)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.catalogs_failed_login_incomplete))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test fun `Back closes the open form before it leaves the page`() {
        viewModel = CatalogsViewModel(store, repository).apply { add() }
        var left = 0
        lateinit var back: () -> Unit
        compose.setContent {
            val dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            back = dispatcher::onBackPressed
            BackHandler { left++ }
            CatalogsSettings(viewModel)
        }
        compose.runOnIdle { back() }
        compose.onNodeWithText(text(R.string.catalogs_empty)).assertExists()
        compose.runOnIdle {
            assertThat(viewModel.form.value).isNull()
            assertThat(left).isEqualTo(0)
            back()
            assertThat(left).isEqualTo(1)
        }
    }

    @Test fun `the upload question says which catalogs are ticked`() {
        store.saveCatalog(SavedCatalog(SavedCatalog.newId(), "Home shelf", AccountCredentials.OpdsOnly("https://home.example/opds")))
        store.saveBearerAccount(server.url("/").toString(), "a@b.c", "tok")
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"revision":"1","catalogs":[]}"""))
        viewModel = CatalogsViewModel(store, repository)
        runBlocking { repository.pull() }
        compose.setContent { CatalogUploadQuestion(viewModel) }
        val row = compose.onNodeWithText("Home shelf")
        row.assertIsOn().performClick()
        row.assertIsOff().performClick()
        row.assertIsOn()
    }
}
