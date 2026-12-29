package io.theficos.ereader.ui.reader

import android.app.Application
import android.content.ClipboardManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.ui.copyText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android 13 shows what was copied; a second message from the app would only cover the page. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ReaderCopyTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test @Config(sdk = [32])
    fun `the app confirms a copy where Android does not`() = check(confirmed = true)

    @Test @Config(sdk = [33])
    fun `the app leaves the confirmation to Android 13`() = check(confirmed = false)

    private fun check(confirmed: Boolean) {
        assertThat(context.copyText("Label", "Some text")).isEqualTo(confirmed)
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        assertThat(clipboard.primaryClip!!.getItemAt(0).text.toString()).isEqualTo("Some text")

        val code = ReaderReference("aaaaaaaaaaaa", 1, 1).toString()
        compose.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Column {
                    ReferenceControls("aaaaaaaaaaaa", Locator(Url("a.xhtml")!!, MediaType.XHTML), { code }, { false })
                }
            }
        }
        compose.onNodeWithText("Copy reference").performClick()
        compose.waitForIdle()
        assertThat(clipboard.primaryClip!!.getItemAt(0).text.toString()).isEqualTo(code)
        if (confirmed) compose.onNodeWithText("Reference copied").assertExists()
        else compose.onNodeWithText("Reference copied").assertDoesNotExist()
    }
}
