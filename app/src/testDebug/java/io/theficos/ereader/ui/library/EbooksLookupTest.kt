package io.theficos.ereader.ui.library

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.queue.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en-rUS")
class EbooksLookupTest {
    @get:Rule val compose = createComposeRule()

    @Test fun lookupRequiresTapAndWarnsBeforeOpeningEdition() {
        var requests = 0
        var captured: List<String>? = null
        val opened = mutableListOf<String>()
        val link = "https://www.ebooks.com/en-us/book/123/"
        val handler = object : UriHandler {
            override fun openUri(uri: String) { opened += uri }
        }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides handler) {
                Column {
                    EbooksLookup(QueueItem("One", "Two", id = "book"), "US", { captured = it }) { title, author, country ->
                        requests++
                        assertThat(title).isEqualTo("One")
                        assertThat(author).isEqualTo("Two")
                        assertThat(country).isEqualTo("US")
                        listOf(EbooksOffer("One", "Two", link, OfferProtection.RESTRICTED, "US$4.99", listOf("9788898790586")))
                    }
                }
            }
        }
        compose.runOnIdle { assertThat(requests).isEqualTo(0) }
        compose.onNodeWithText("Check EPUBs on eBooks.com here").performClick()
        compose.onNodeWithText("DRM required", substring = true).assertExists()
        compose.runOnIdle {
            assertThat(requests).isEqualTo(1)
            assertThat(opened).isEmpty()
        }
        compose.onNodeWithText("US$4.99").assertExists()
        compose.onNodeWithText("One").performClick()
        compose.runOnIdle { assertThat(captured).containsExactly("9788898790586") }
        compose.runOnIdle { assertThat(opened).containsExactly(link) }
    }
}
