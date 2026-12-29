package io.theficos.ereader.ui.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import io.theficos.ereader.reader.ReaderPreferences
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class FontSettingsAccessibilityTest {
    @get:Rule val compose = createComposeRule()
    @Test fun `reader preference switches have one named actionable node and size has a name`() {
        compose.setContent { MaterialTheme { FontSettingsSheet(ReaderPreferences(), {}, {}) } }
        val switch = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        listOf("Use the book's paragraph styling", "Tap to turn pages", "Full-screen reading", "Keep screen awake").forEach { label ->
            // Names are checked on the merged actionable node, never inferred from adjacent text.
            compose.onNodeWithText(label).performScrollTo().assert(switch)
            compose.onAllNodes(hasText(label) and switch).assertCountEquals(1)
        }
        compose.onNodeWithContentDescription("Font size: 1.0x").performScrollTo()
    }

    @Test fun `type settings open at half height so the page shows each change`() {
        compose.setContent { MaterialTheme { FontSettingsSheet(ReaderPreferences(), {}, {}) } }
        // The handle offers to expand only a sheet that is not at full height.
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).assertExists()
    }
}
