package io.theficos.ereader.ui.catalog

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.queue.QueueState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class CatalogSelectorTest {
    @get:Rule val compose = createComposeRule()

    @Test fun canReturnFromHostedBooksToASingleSavedCatalog() {
        val catalog = SavedCatalog("one", "My feed", null)
        var selected: Pair<CatalogSource, String?>? = null
        compose.setContent {
            CatalogSelector(
                source = CatalogSource.HOSTED, catalogs = listOf(catalog), activeId = catalog.id,
                queue = QueueState(), hasHosted = true, conversionCount = 2,
            ) { source, id -> selected = source to id }
        }
        compose.onNodeWithText("Books on your server").performClick()
        compose.onNodeWithText("Reading queue · 2").assertIsDisplayed()
        compose.onNodeWithText("My feed").performClick()
        compose.runOnIdle { assertThat(selected).isEqualTo(CatalogSource.OPDS to catalog.id) }
    }
}
