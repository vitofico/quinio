package io.theficos.ereader.ui.main

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class ProfileScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun profileRetainsPageAcrossNavigationAndRestorationButNotAccountSwitch() {
        var owner by mutableStateOf("first")
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MainScaffold(initial = Tab.PROFILE, stateOwner = owner) { tab, padding ->
                if (tab == Tab.PROFILE) {
                    ProfileScreen(
                        contentPadding = padding,
                        statistics = { Text("Statistics body") },
                        recommendations = { Text("Recommendations body") },
                    )
                }
            }
        }
        compose.onNodeWithText("Statistics body").assertIsDisplayed()
        compose.onNodeWithText("My tastes").performClick().assertIsSelected()
        compose.onNodeWithText("Recommendations").performScrollTo().performClick()
        compose.onNodeWithText("Recommendations body").assertIsDisplayed()
        val settings = hasText("Settings") and hasClickAction()
        val profile = hasText("Profile") and hasClickAction()
        compose.onNode(settings).performClick().assertIsSelected()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(settings).assertIsSelected()
        compose.onNode(profile).performClick().assertIsSelected()
        compose.onNodeWithText("Recommendations body").assertIsDisplayed()
        compose.runOnIdle { owner = "second" }
        compose.onNodeWithText("Statistics body").assertIsDisplayed()
    }

    @Test fun requestedPageIsConsumedOnceAndCanBeChangedByReader() {
        var page by mutableStateOf<ProfilePage?>(ProfilePage.RECOMMENDATIONS)
        var calls = 0
        compose.setContent {
            MainScaffold(initial = Tab.PROFILE) { _, padding ->
                ProfileScreen(
                    contentPadding = padding,
                    requestedPage = page,
                    onPageHandled = { page = null; calls++ },
                    statistics = { Text("Statistics body") },
                    recommendations = { Text("Recommendations body") },
                )
            }
        }
        compose.onNodeWithText("Recommendations body").assertIsDisplayed()
        compose.onNodeWithText("Statistics").performScrollTo().performClick()
        compose.onNodeWithText("Statistics body").assertIsDisplayed()
        compose.runOnIdle { assertThat(calls).isEqualTo(1) }
    }
}
