package io.theficos.ereader.ui.reader

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.core.model.HighlightColour
import org.junit.Test
import kotlinx.serialization.json.*

class NotebookSearchTest {
    private val passage = Highlight("one", DocumentIdentity(contentHash = "hash"), "loc", "The unopened letter", HighlightColour.YELLOW,
        "A Journey", "Ada Reader", 1, 1, comment = "Why avoid the truth?")
    @Test fun `notebook searches every field with all case-insensitive terms and keeps notes without a download`() {
        assertThat(searchNotebook(listOf(passage), "ADA truth")).containsExactly(passage)
        assertThat(searchNotebook(listOf(passage), "journey letter")).containsExactly(passage)
        assertThat(searchNotebook(listOf(passage), "missing")).isEmpty()
        assertThat(searchNotebook(listOf(passage), "  ")).containsExactly(passage)
    }
}
