package io.theficos.ereader.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import io.theficos.ereader.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class AppearanceSettingsTest {
    @get:Rule val composeRule = createComposeRule()

    @Test fun `choosing a theme and choosing a mode are independent`() {
        composeRule.setContent {
            var theme by remember { mutableStateOf(AppTheme()) }
            AppearanceSettings(
                theme,
                onFamilyChange = { theme = theme.copy(family = it) },
                onModeChange = { theme = theme.copy(mode = it) },
            )
        }

        val paper = composeRule.onNodeWithText("Paper / Ink")
        val aegean = composeRule.onNodeWithText("Aegean")
        val malachite = composeRule.onNodeWithText("Malachite")
        val dark = composeRule.onNodeWithText("Dark")
        val light = composeRule.onNodeWithText("Light")
        paper.assertIsSelected()

        dark.performSemanticsAction(SemanticsActions.OnClick)
        dark.assertIsSelected()
        aegean.assertIsEnabled().performClick()
        aegean.assertIsSelected()
        dark.assertIsSelected()

        light.performSemanticsAction(SemanticsActions.OnClick)
        aegean.assertIsSelected()
        malachite.assertIsEnabled().performClick()
        malachite.assertIsSelected()
        light.assertIsSelected()
        paper.assertIsEnabled()
    }
}
