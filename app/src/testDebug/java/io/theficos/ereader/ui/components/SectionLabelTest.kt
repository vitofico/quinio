package io.theficos.ereader.ui.components

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SectionLabelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `a screen reader can jump to a section`() {
        compose.setContent { SectionLabel("Sync") }
        compose.onNodeWithText("SYNC").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }
}
