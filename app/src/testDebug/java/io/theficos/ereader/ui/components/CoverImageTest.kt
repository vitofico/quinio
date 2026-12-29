package io.theficos.ereader.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class CoverImageTest {
    @get:Rule val compose = createComposeRule()
    private var source by mutableStateOf<Any?>(null)

    private fun drawnInitials() = compose.onAllNodesWithText("FH", useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun `the drawn cover reads as one image and gives way to a loaded one`() {
        compose.setContent { CoverImage(source, "Dune", "Frank Herbert", Modifier.size(60.dp, 90.dp)) }
        fun assertOneImage() {
            compose.onNodeWithText("FH").assertDoesNotExist()
            compose.onNodeWithContentDescription("Dune")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))
        }
        assertOneImage()
        source = File("missing-cover")
        compose.waitForIdle()
        assertOneImage()
        check(drawnInitials() == 1)
        source = Bitmap.createBitmap(6, 9, Bitmap.Config.ARGB_8888)
        compose.waitUntil(10_000) { drawnInitials() == 0 }
        assertOneImage()
        source = null
        compose.waitUntil(10_000) { drawnInitials() == 1 }
    }

    @Test fun `a cover beside its title says nothing of its own`() {
        compose.setContent { CoverImage(source, "Dune", "Frank Herbert", Modifier.size(60.dp, 90.dp), contentDescription = null) }
        fun assertSilent() {
            compose.onNodeWithContentDescription("Dune").assertDoesNotExist()
            compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image)).assertDoesNotExist()
            compose.onNodeWithText("FH").assertDoesNotExist()
        }
        assertSilent()
        source = Bitmap.createBitmap(6, 9, Bitmap.Config.ARGB_8888)
        compose.waitUntil(10_000) { drawnInitials() == 0 }
        assertSilent()
    }
}
