package io.theficos.ereader.ui.bookdetail

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.ai.COVER_KEEP
import io.theficos.ereader.data.ai.COVER_PAINT
import io.theficos.ereader.ui.englishContext
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class QuickCoverSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `the cover chooser offers generation then retry before a cover can be applied`() {
        var sheet by mutableStateOf(CoverSheetState(listOf(COVER_KEEP, COVER_PAINT), canRegenerate = true))
        var requests = 0
        val book = Document(
            id = 1,
            identity = DocumentIdentity(contentHash = "book"),
            title = "I promessi sposi",
            author = "Alessandro Manzoni",
            downloadUrl = "",
            localPath = "",
            coverPath = null,
            downloadedAt = 0,
        )
        val context = englishContext()
        compose.setContent {
            MaterialTheme {
                QuickCoverSheet(
                    sheet = sheet,
                    shown = book,
                    onChoose = { sheet = sheet.copy(choice = it) },
                    onLoad = { requests++ },
                    onSave = { error("No cover can be applied without a preview") },
                    onClose = {},
                )
            }
        }

        val illustration = compose.onNodeWithText(context.getString(R.string.details_cover_paint))
        illustration.performSemanticsAction(SemanticsActions.OnClick)
        illustration.assertIsSelected()
        compose.onNodeWithText(context.getString(R.string.details_cover_use)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.details_cover_generate)).assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertThat(requests).isEqualTo(1)
            sheet = sheet.copy(error = uiText(R.string.details_cover_generation_failed))
        }
        compose.onNodeWithText(context.getString(R.string.common_retry)).assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertThat(requests).isEqualTo(2) }
    }
}
