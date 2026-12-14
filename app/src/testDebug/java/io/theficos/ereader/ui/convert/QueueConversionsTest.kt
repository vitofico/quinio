package io.theficos.ereader.ui.convert

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.library.convert.Conversion
import io.theficos.ereader.data.library.convert.ConversionStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class QueueConversionsTest {
    @get:Rule val compose = createComposeRule()

    private fun conversion(status: ConversionStatus) = Conversion(
        id = status.name, fileName = "${status.name}.pdf", bytes = 1024, status = status,
        problem = null, detail = null, review = null, waitingUntil = null, documentId = null,
        canCancel = status == ConversionStatus.QUEUED, canRetry = status == ConversionStatus.FAILED,
        canRemove = false, updatedAt = 0,
    )

    @Test fun onlyActiveAndFailedConversionsAppearInQueue() {
        assertThat(ConversionStatus.entries.filter { conversion(it).inReadingQueue() }).containsExactly(
            ConversionStatus.UPLOADING, ConversionStatus.QUEUED, ConversionStatus.CONVERTING,
            ConversionStatus.IMPORTING, ConversionStatus.FAILED,
        )
    }

    @Test fun conversionControlsTargetTheRelevantJob() {
        var canceled: String? = null
        var retried: String? = null
        compose.setContent {
            Column {
                listOf(ConversionStatus.QUEUED, ConversionStatus.FAILED).forEach {
                    val row = conversion(it)
                    ConversionCard(
                        row, onCancel = { canceled = row.id }, onRetry = { retried = row.id },
                        onRemove = {}, onOpenBook = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Retry").performClick()
        compose.runOnIdle {
            assertThat(canceled).isEqualTo("QUEUED")
            assertThat(retried).isEqualTo("FAILED")
        }
    }
}
