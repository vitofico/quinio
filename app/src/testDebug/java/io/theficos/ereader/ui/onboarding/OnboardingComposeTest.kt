package io.theficos.ereader.ui.onboarding

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Compose-level smoke tests for the first-launch surfaces. Mirrors
 * `LibraryScreensComposeTest`: Robolectric provides the Looper/Choreographer
 * the Compose test rule needs, SDK 33 matches the rest of the suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class OnboardingComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test fun welcome_screen_shows_three_paths() {
        composeRule.setContent {
            WelcomeScreen(
                onConnectServer = {},
                onCloudSignIn = {},
                onSkipOffline = {},
            )
        }
        composeRule.onNodeWithText("Connect to my server").assertIsDisplayed()
        composeRule.onNodeWithText("Quinio Cloud is coming soon").assertIsDisplayed()
        composeRule.onNodeWithText("Read on this device").assertIsDisplayed()
    }

    @Test fun welcome_screen_skip_fires_callback() {
        var skipped = false
        composeRule.setContent {
            WelcomeScreen(
                onConnectServer = {},
                onCloudSignIn = {},
                onSkipOffline = { skipped = true },
            )
        }
        composeRule.onNodeWithText("Read on this device").performClick()
        assert(skipped) { "Skip callback did not fire" }
    }

    @Test fun cloud_coming_soon_renders_static_copy() {
        composeRule.setContent {
            CloudComingSoonScreen(onBack = {})
        }
        composeRule.onNodeWithText("Quinio Cloud is coming soon").assertIsDisplayed()
        composeRule.onNodeWithText("Back").assertIsDisplayed()
    }

    @Config(qualifiers = "w320dp-h360dp")
    @Test fun cloud_coming_soon_scrolls_to_back_with_large_text() {
        var left = false
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                CloudComingSoonScreen(onBack = { left = true })
            }
        }
        composeRule.onNodeWithText("Back").performScrollTo().assertIsDisplayed().performClick()
        composeRule.runOnIdle { assert(left) { "Back could not be reached" } }
    }
}
