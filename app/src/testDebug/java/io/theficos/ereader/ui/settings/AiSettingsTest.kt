package io.theficos.ereader.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.ai.AiConfig
import io.theficos.ereader.data.ai.AiPreferences
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class AiSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `missing AI settings say why and what to do`() {
        var signedIn by mutableStateOf(false)
        var expired by mutableStateOf(false)
        var state by mutableStateOf(AiState())
        var signIns = 0
        var retries = 0
        compose.setContent { AiUnavailable(signedIn, expired, state, { signIns++ }, { retries++ }) }

        compose.onNodeWithText("Sign in to Quinio to use AI features.").assertIsDisplayed()
        compose.onNodeWithText("Sign in to Quinio").performClick()
        signedIn = true
        expired = true
        compose.onNodeWithText("Sign in to Quinio again").performClick()
        expired = false
        compose.onNodeWithText("Loading…").assertIsDisplayed()
        state = AiState(configFailed = true)
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("AI not configured").assertDoesNotExist()
        state = AiState(config = AiConfig(configured = false))
        compose.onNodeWithText("AI not configured").assertIsDisplayed()
        compose.runOnIdle {
            assertThat(signIns).isEqualTo(2)
            assertThat(retries).isEqualTo(1)
        }
    }

    @Test fun `the whole AI row is one switch, off limits while a change is saved`() {
        var state by mutableStateOf(AiState(preferences = AiPreferences(aiEnabled = false)))
        var asked: Boolean? = null
        compose.setContent { AiSwitch(AiConfig(configured = true), state) { asked = it } }
        val row = compose.onNodeWithText("Enable AI features for this account")
        row.assertIsOff().performClick()
        compose.runOnIdle { assertThat(asked).isTrue() }
        state = state.copy(toggling = true)
        row.assertIsNotEnabled()
    }

    @Test fun `a menu setting reads as its name and value and marks the current choice`() {
        var picked: String? = null
        compose.setContent {
            MenuSetting("Tone", "How it is written", "Casual", "casual",
                listOf(MenuChoice("neutral", "Neutral"), MenuChoice("casual", "Casual")), true) { picked = it }
        }
        compose.onNodeWithContentDescription("Tone, Casual").performClick()
        compose.onNodeWithText("Neutral").assertIsNotSelected()
        compose.onNode(androidx.compose.ui.test.isSelected()).assertIsSelected()
        compose.onNodeWithText("Neutral").performClick()
        compose.runOnIdle { assertThat(picked).isEqualTo("neutral") }
    }

    @Test fun `the reader profile is deleted only after a confirmation`() {
        var deleted = 0
        compose.setContent { DeleteReaderProfile(deleting = false) { deleted++ } }
        val delete = compose.onNodeWithText("Delete reader profile")
        delete.performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertThat(deleted).isEqualTo(0) }
        delete.performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.runOnIdle { assertThat(deleted).isEqualTo(1) }
    }
}
