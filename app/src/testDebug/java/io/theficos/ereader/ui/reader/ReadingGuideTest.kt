package io.theficos.ereader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class ReadingGuideTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `line is off by default and adjustment survives a toggle`() {
        val guide = ReadingGuideState()
        compose.setContent {
            MaterialTheme { Column { ReadingGuideControls(guide) } }
        }
        val toggle = compose.onNodeWithText("Reading guide")
        toggle.assertIsOff().performClick()
        compose.onNodeWithContentDescription("Guide position 50%")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(85f) }
        compose.onNodeWithContentDescription("Guide thickness 2 dp")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
        toggle.assertIsOn().performClick()
        compose.onNodeWithContentDescription("Guide position 85%").assertDoesNotExist()
        toggle.performClick()
        compose.onNodeWithContentDescription("Guide position 85%").assertExists()
        compose.onNodeWithContentDescription("Guide thickness 6 dp").assertExists()
        compose.runOnIdle {
            guide.move(-100)
            assertThat(guide.position).isEqualTo(2)
            guide.move(100)
            assertThat(guide.position).isEqualTo(98)
        }
    }

    @Test fun `a touch through the guide reaches the book without a viewport change`() {
        val guide = ReadingGuideState()
        var taps = 0
        val sizes = mutableListOf<IntSize>()
        compose.setContent {
            MaterialTheme {
                ReaderPageArea(
                    insets = WindowInsets(0, 0, 0, 0),
                    verticalMargin = 12.dp,
                    background = Color.White,
                    onViewportChanged = { sizes.add(it) },
                    guide = guide,
                ) {
                    Box(Modifier.fillMaxSize().testTag("book").clickable { taps++ })
                }
            }
        }
        val initial = compose.runOnIdle { sizes.toList() }
        assertThat(initial).isNotEmpty()
        compose.runOnIdle { guide.enabled = true }
        compose.onNodeWithTag("book").performTouchInput { click(center) }
        compose.runOnIdle {
            assertThat(taps).isEqualTo(1)
            guide.move(3)
            guide.thickness = 8
        }
        compose.runOnIdle { guide.enabled = false }
        compose.runOnIdle { assertThat(sizes).isEqualTo(initial) }
    }
}
