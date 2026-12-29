package io.theficos.ereader.ui.onboarding

import android.app.Application
import android.provider.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.quire.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en")
class PairingScannerTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test fun `another QR code is named as such and scanning goes on`() {
        val code = PairingCode("https://quinio.example", "t".repeat(24))
        val seen = mutableStateOf("https://quinio.example")
        val keys = mutableListOf<Int>()
        val read = mutableListOf<PairingCode>()
        compose.setContent {
            PairingScanner(granted = true, denied = false, onCode = { read += it }, onCancel = {}) { onDecoded, rearmKey ->
                keys += rearmKey
                Button(onClick = { onDecoded(seen.value) }) { Text("camera") }
            }
        }
        val misread = compose.onNodeWithText(context.getString(R.string.quire_pairing_misread))
        misread.assertDoesNotExist()
        compose.onNodeWithText("camera").performClick()
        misread.assertExists()
        compose.runOnIdle {
            assertThat(read).isEmpty()
            assertThat(keys.last()).isEqualTo(1)
            seen.value = code.toUri()
        }
        compose.onNodeWithText("camera").performClick()
        compose.runOnIdle { assertThat(read).containsExactly(code) }
    }

    @Test fun `a refused camera leads to the app's system settings`() {
        compose.setContent {
            PairingScanner(granted = false, denied = true, onCode = {}, onCancel = {}) { _, _ -> error("No camera") }
        }
        compose.onNodeWithText(context.getString(R.string.notify_open_settings)).performClick()
        compose.runOnIdle {
            val intent = shadowOf(context).nextStartedActivity
            assertThat(intent.action).isEqualTo(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            assertThat(intent.data?.schemeSpecificPart).isEqualTo(context.packageName)
        }
    }
}
