package io.theficos.ereader.ui.settings

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.queue.QueueStore
import io.theficos.quire.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class SettingsPagesTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun indexOpensEachSectionInIsolationAndReturnsToUpdates() {
        var updates = false
        compose.setContent {
            SettingsPages(true, { updates = true }, null, {}) { page -> Text("page-${page.name}") }
        }
        for (page in SettingsPage.entries) {
            compose.onNodeWithText(context.getString(page.title)).performScrollTo().performClick()
            compose.onNodeWithText("page-${page.name}").assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.whats_new_title)).assertDoesNotExist()
            compose.onNodeWithContentDescription(context.getString(R.string.common_back)).performClick()
        }
        compose.onNodeWithText(context.getString(R.string.whats_new_title)).performScrollTo().performClick()
        compose.runOnIdle { assertThat(updates).isTrue() }
    }

    @Test fun requestedPageSurvivesRecreationWithoutReopeningAfterBack() {
        val restore = StateRestorationTester(compose)
        var requested by mutableStateOf<SettingsPage?>(SettingsPage.AI)
        var handled = 0
        restore.setContent {
            SettingsPages(false, {}, requested, { requested = null; handled++ }) { Text("page-${it.name}") }
        }
        compose.onNodeWithText("page-AI").assertIsDisplayed()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("page-AI").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.common_back)).performClick()
        compose.onNodeWithText("page-AI").assertDoesNotExist()
        compose.runOnIdle { assertThat(handled).isEqualTo(1) }
    }

    @Test fun queueNetworkUsesExistingOwnerPreferenceWithoutPausingOrChangingOtherAccounts() {
        val store = QueueStore(context, "home")
        store.setWifiOnly(true)
        compose.setContent { QueueNetworkSettings(store) }
        val toggle = compose.onNodeWithText(context.getString(R.string.settings_wifi))
        toggle.assertIsOn().performClick()
        toggle.assertIsOff()
        compose.runOnIdle {
            assertThat(QueueStore(context, "home").state.value.wifiOnly).isFalse()
            assertThat(store.state.value.paused).isFalse()
            assertThat(QueueStore(context, "other").state.value.wifiOnly).isFalse()
        }
    }
}
