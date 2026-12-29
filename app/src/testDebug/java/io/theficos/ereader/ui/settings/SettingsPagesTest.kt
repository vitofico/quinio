package io.theficos.ereader.ui.settings

import android.content.Context
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.sync.SyncWork
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.reader.ReaderPreferences
import io.theficos.ereader.ui.onboarding.PairingCode
import io.theficos.quire.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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

    @Test @Config(qualifiers = "en-w1280dp-h800dp")
    fun pagesKeepAReadableWidthInTheMiddleOfAWideScreen() {
        compose.setContent {
            SettingsPages(false, {}, null, {}) { Text("body", Modifier.fillMaxWidth()) }
        }
        fun assertCentred(node: SemanticsNodeInteraction) {
            val bounds = node.getUnclippedBoundsInRoot()
            assertThat(bounds.right - bounds.left).isAtMost(640.dp)
            assertThat((bounds.left + bounds.right).value / 2).isWithin(1f).of(640f)
        }
        assertCentred(compose.onNodeWithText(context.getString(SettingsPage.READER.title)))
        compose.onNodeWithText(context.getString(SettingsPage.READER.title)).performScrollTo().performClick()
        assertCentred(compose.onNodeWithText("body"))
    }

    @Test fun textSizeSlidersReadTheirNameAndShownValue() {
        compose.setContent { Column { TextSizeSliders(ReaderPreferences(fontScale = 1.2, lineSpacing = 1.4), {}, {}) } }
        compose.onNodeWithContentDescription("Font size").assert(hasStateDescription("1.2x"))
        compose.onNodeWithContentDescription("Line spacing").assert(hasStateDescription("1.4"))
    }

    @Test fun legacySignInFieldsMoveOnAndTheLastOneSaves() {
        var saved = 0
        val filled = CalibreUiState("https://books.example", "alice", "pw", "", saved = false)
        compose.setContent { Column { LegacySignInForm(filled, {}, {}, {}, {}, { saved++ }) } }
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performClick().performImeAction()
        fields[1].assertIsFocused().performImeAction()
        fields[2].assertIsFocused().performImeAction()
        fields[3].assertIsFocused().performImeAction()
        compose.runOnIdle { assertThat(saved).isEqualTo(1) }
    }

    @Test fun syncNowSaysWhatBecameOfTheTap() {
        var work by mutableStateOf(SyncWork.WAITING)
        compose.setContent { SyncNowButton(work, enabled = true) {} }
        compose.onNodeWithText("Waiting for a connection").assertIsDisplayed()
        compose.onNodeWithText("Sync now").assertIsEnabled()
        work = SyncWork.RUNNING
        compose.onNodeWithText("Syncing…").assertIsDisplayed()
        compose.onNodeWithText("Sync now").assertIsNotEnabled()
    }

    @Test fun aboutShowsAVersionToCopyAndLicencesAsAButton() {
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).versionName = "2026.1.2"
        compose.setContent { AboutPage({}) }
        compose.onNodeWithText("Version 2026.1.2").performClick()
        compose.runOnIdle {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip!!
            assertThat(clip.getItemAt(0).text.toString()).isEqualTo("Version 2026.1.2")
        }
        compose.onNodeWithText("Open-source licenses").assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    @Test fun anExpiredPairingCodeOffersANewOne() {
        var pairing by mutableStateOf<PairingState>(PairingState.Ready(PairingCode("https://quinio.example", "t".repeat(24)), 65))
        var asked = 0
        compose.setContent { PairingDialog(pairing, onNewCode = { asked++ }, onDismiss = {}) }
        compose.onNodeWithText("Expires in 01:05").assertExists()
        compose.onNodeWithText("New code").assertDoesNotExist()
        compose.onNodeWithText("Close").assertIsDisplayed()
        pairing = PairingState.Expired
        compose.onNodeWithText("This code has expired.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Add another device").assertDoesNotExist()
        compose.onNodeWithText("New code").performClick()
        pairing = PairingState.Failed
        compose.onNodeWithText("New code").performClick()
        compose.runOnIdle { assertThat(asked).isEqualTo(2) }
    }

    @Test fun aLongDownloadListComposesOnlyWhatIsShown() {
        val books = List(1_000) { StorageBook(it.toLong(), "Book $it", "", 1_000, it.toLong(), "Catalog", null) }
        var removed = emptySet<Long>()
        compose.setContent {
            StorageBudgetDialog(StorageBudgetUiState(StorageBudgetPreview("owner", books)), { removed = it }, {}, {}, {})
        }
        assertThat(compose.onAllNodes(isToggleable()).fetchSemanticsNodes().size).isLessThan(20)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Book 900"))
        compose.onNodeWithText("Book 900").performClick()
        compose.onNodeWithText(context.getString(R.string.storage_budget_remove)).performClick()
        compose.runOnIdle { assertThat(removed).containsExactly(900L) }
    }
}
