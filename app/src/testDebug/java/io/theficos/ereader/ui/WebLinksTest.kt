package io.theficos.ereader.ui

import android.content.ActivityNotFoundException
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performFirstLinkClick
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.ai.BookInsightPayload
import io.theficos.ereader.data.ai.Citation
import io.theficos.ereader.ui.bookdetail.InsightSection
import io.theficos.ereader.ui.bookdetail.InsightUiState
import io.theficos.quire.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class WebLinksTest {
    @get:Rule val compose = createComposeRule()

    private val opened = mutableListOf<String>()
    private var failure: RuntimeException? = null
    private val browser = object : UriHandler {
        override fun openUri(uri: String) {
            failure?.let { throw it }
            opened += uri
        }
    }

    @Test fun `only web addresses are opened and a missing browser is no crash`() {
        assertThat(browser.openWebLink("https://books.example/1")).isTrue()
        assertThat(browser.openWebLink("intent://books.example#Intent;scheme=https;end")).isFalse()
        assertThat(browser.openWebLink("javascript:alert(1)")).isFalse()
        assertThat(opened).containsExactly("https://books.example/1")
        for (thrown in listOf(ActivityNotFoundException(), IllegalArgumentException(), SecurityException())) {
            failure = thrown
            assertThat(browser.openWebLink("https://books.example/1")).isFalse()
        }
    }

    @Test fun `an insight source is a link that opens, or says that it could not`() {
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides browser) {
                InsightSection(
                    InsightUiState.Loaded(
                        BookInsightPayload(intro = "About"),
                        listOf(
                            Citation(kind = "other", title = "Bad source", url = "intent://x#Intent;end"),
                            Citation(kind = "other", title = "Good source", url = "https://books.example/2"),
                        ),
                    ),
                    onRetry = {},
                )
            }
        }
        val sources = compose.onNodeWithText("Bad source", substring = true)
        sources.performFirstLinkClick()
        compose.runOnIdle { assertThat(opened).containsExactly("https://books.example/2") }

        failure = ActivityNotFoundException()
        sources.performFirstLinkClick()
        compose.runOnIdle {
            assertThat(ShadowToast.getTextOfLatestToast()).isEqualTo(englishContext().getString(R.string.error_open_link))
        }
    }
}
