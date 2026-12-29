package io.theficos.ereader.ui.onboarding

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.auth.CalibreCredentialStore
import io.theficos.ereader.data.opds.CatalogSyncClient
import io.theficos.ereader.data.opds.CatalogSyncRepository
import io.theficos.ereader.data.opds.ServerProbeResult
import io.theficos.ereader.ui.catalog.FakeAndroidKeyStore
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class ConnectServerScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val submitted = mutableListOf<List<String?>>()

    private fun text(id: Int) = context.getString(id)
    private fun field(id: Int) = compose.onNode(hasContentDescription(text(id)) and hasSetTextAction())

    @Composable
    private fun Result(probe: ServerProbeResult) = Panel(ConnectServerViewModel.UiState.Result(probe))

    @Composable
    private fun Panel(state: ConnectServerViewModel.UiState) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ResultPanel(
                state = state,
                onSaveCatalog = { _, user, password -> submitted += listOf(user, password) },
                onVerifyBearer = { base, email, password -> submitted += listOf(base, email, password) },
            )
        }
    }

    @Test fun `Go on the address checks the server unless the address is empty`() {
        FakeAndroidKeyStore.setup()
        val store = CalibreCredentialStore(context).apply { clear() }
        val viewModel = ConnectServerViewModel(
            store,
            CatalogSyncRepository(store, CatalogSyncClient({ null }, OkHttpClient())) { _, _ -> },
            // Never advanced: a started check stays visible as Probing.
            ioDispatcher = StandardTestDispatcher(),
        )
        try {
            compose.setContent { ConnectServerScreen(viewModel, onBack = {}, onCompleted = {}) }
            val address = field(R.string.common_server_url)
            address.performTextClearance()
            address.performImeAction()
            compose.runOnIdle { assertThat(viewModel.state.value).isEqualTo(ConnectServerViewModel.UiState.Idle) }
            address.performTextInput("https://books.example")
            address.performImeAction()
            compose.runOnIdle {
                assertThat(viewModel.state.value).isInstanceOf(ConnectServerViewModel.UiState.Probing::class.java)
            }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test fun `Go on the password signs in once both fields are filled`() {
        compose.setContent { Result(ServerProbeResult.NativeAuth("https://quinio.example")) }
        field(R.string.common_password).performTextInput("secret")
        field(R.string.common_password).performImeAction()
        compose.runOnIdle { assertThat(submitted).isEmpty() }
        field(R.string.common_email).performTextInput("a@b.c")
        field(R.string.common_password).performImeAction()
        compose.runOnIdle { assertThat(submitted).containsExactly(listOf("https://quinio.example", "a@b.c", "secret")) }
    }

    @Test fun `catalog passwords stay out of the saved state while the user name is kept`() {
        var shown by mutableStateOf<ServerProbeResult?>(null)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { shown?.let { Result(it) } }
        for ((probe, user, password) in listOf(
            Triple(ServerProbeResult.Calibre("https://books.example"), R.string.common_username, R.string.common_password),
            Triple(ServerProbeResult.GenericOpds("https://books.example/opds", true), R.string.common_catalog_username, R.string.common_catalog_password),
        )) {
            shown = probe
            compose.waitForIdle()
            field(user).performScrollTo().performTextInput("alice")
            field(password).performScrollTo().performTextInput("secret")
            restoration.emulateSavedInstanceStateRestore()
            field(user).assert(hasText("alice"))
            assertThat(typed(password)).isEmpty()
        }
    }

    @Test fun `password managers can tell the fields apart and the password can be shown`() {
        compose.setContent { Result(ServerProbeResult.Calibre("https://books.example")) }
        fun type(value: ContentType) = SemanticsMatcher.expectValue(SemanticsProperties.ContentType, value)
        field(R.string.common_username).assert(type(ContentType.Username))
        field(R.string.common_password).assert(type(ContentType.Password)).performTextInput("secret")
        assertThat(typed(R.string.common_password)).isEqualTo("\u2022".repeat(6))
        compose.onNodeWithContentDescription(text(R.string.onboarding_show_password)).performClick()
        assertThat(typed(R.string.common_password)).isEqualTo("secret")
        compose.onNodeWithContentDescription(text(R.string.onboarding_hide_password)).performClick()
        assertThat(typed(R.string.common_password)).isEqualTo("\u2022".repeat(6))
    }

    @Test fun `the kind of account is chosen by its text`() {
        compose.setContent { Result(ServerProbeResult.Both("https://books.example")) }
        val catalog = compose.onNode(
            hasText(text(R.string.quire_account_calibre_catalog)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
        )
        catalog.assertIsNotSelected().performClick()
        catalog.assertIsSelected()
        field(R.string.common_username).assertExists()
        compose.onNode(hasText(text(R.string.quire_account_sign_in)) and isSelectable()).assertIsNotSelected()
    }

    @Test fun `a failed sign-in is announced`() {
        compose.setContent { Panel(ConnectServerViewModel.UiState.VerificationFailed(uiText(R.string.common_couldn_t_sign_in))) }
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertCountEquals(1)
    }

    private fun typed(id: Int) =
        field(id).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
}
