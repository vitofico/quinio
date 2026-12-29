package io.theficos.ereader.ui.taste

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.taste.*
import io.theficos.ereader.ui.settings.RatingSyncControls
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en-rUS")
class TasteUiTest {
    @get:Rule val compose = createComposeRule()
    private val estimate = TasteEstimate(77, 50, 42, listOf(TasteReason.NOTES), 7, TasteGenre.FICTION, "light")

    @Test fun finishPromptIsBlindAndRequiresExplicitSave() {
        var rating: Int? = null
        compose.setContent {
            FinishRatingDialog("Book", onRate = { rating = it }, onDismiss = {}, onDisable = {})
        }
        compose.onNodeWithText("Estimated enjoyment").assertDoesNotExist()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithContentDescription("4 out of 5").performClick()
        compose.runOnIdle { assertThat(rating).isNull() }
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertThat(rating).isEqualTo(4) }
    }

    @Test fun bookShowsDistinctScoresAndRatingCanBeRemoved() {
        var vote: Int? = 5
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                BookTasteContent(vote, estimate) { vote = it }
            }
        }
        compose.onNodeWithText("77/100").assertExists()
        compose.onNodeWithText("3.0/5").assertExists()
        compose.onNodeWithText("42/100").assertExists()
        compose.onNodeWithText("How was this estimated?").performScrollTo().performClick()
        compose.onNodeWithText("Notes and highlights", substring = true).assertExists()
        compose.onNodeWithText("Remove rating").performScrollTo().performClick()
        compose.runOnIdle { assertThat(vote).isNull() }
    }

    @Test fun bookSaysItIsEstimatingUntilTheEstimatesAreKnown() {
        var loading by mutableStateOf(true)
        compose.setContent { BookTasteContent(null, null, loading) {} }
        compose.onNodeWithText("More reading is needed for an estimate.").assertDoesNotExist()
        compose.onNodeWithText("Working out an estimate…").assertExists()
        loading = false
        compose.onNodeWithText("More reading is needed for an estimate.").assertExists()
        compose.onNodeWithText("Working out an estimate…").assertDoesNotExist()
    }

    @Test fun syncRequiresOptIn() {
        var enabled = false
        compose.setContent {
            Column { RatingSyncControls(false, RatingSyncStatus.OFF, { enabled = it }, {}) }
        }
        compose.onNodeWithText("With AI enabled", substring = true).assertExists()
        compose.runOnIdle { assertThat(enabled).isFalse() }
        compose.onNodeWithText("Sync my ratings").performClick()
        compose.runOnIdle { assertThat(enabled).isTrue() }
    }

    @Test fun engagementIsNotSubstitutedForMissingRatings() {
        val records = mapOf("a" to estimate, "b" to estimate.copy(engagement = 99, genre = TasteGenre.HISTORY))
        val votes = mapOf("a" to 3)
        assertThat(topGenres(records) { key, _ -> votes[key] }).containsExactly(GenreScore(TasteGenre.FICTION, 3.0, 1))
        assertThat(topGenres(records) { _, e -> e.engagement }.first().genre).isEqualTo(TasteGenre.HISTORY)
    }
}
