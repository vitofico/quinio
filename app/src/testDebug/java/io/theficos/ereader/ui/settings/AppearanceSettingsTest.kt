package io.theficos.ereader.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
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

    @Test fun `the mode choices stack on a narrow screen with larger text`() {
        composeRule.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.4f)) {
                Box(Modifier.width(144.dp)) {
                    AppearanceSettings(AppTheme(), onFamilyChange = {}, onModeChange = {})
                }
            }
        }

        val system = composeRule.onNodeWithText("System")
        val light = composeRule.onNodeWithText("Light")
        val dark = composeRule.onNodeWithText("Dark")
        system.assertIsSelected()
        light.assertIsEnabled()
        dark.assertIsEnabled()
        assertThat(light.getUnclippedBoundsInRoot().top.value)
            .isAtLeast(system.getUnclippedBoundsInRoot().bottom.value)
        assertThat(dark.getUnclippedBoundsInRoot().top.value)
            .isAtLeast(light.getUnclippedBoundsInRoot().bottom.value)
    }
}
