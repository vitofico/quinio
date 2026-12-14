package io.theficos.ereader.ui.reader

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.core.model.HighlightColour
import org.junit.Test

class NotebookSearchTest {
    private val passage = Highlight("one", DocumentIdentity(contentHash = "hash"), "loc", "The unopened letter", HighlightColour.YELLOW,
        "A Journey", "Ada Reader", 1, 1, comment = "Why avoid the truth?")
    @Test fun `notebook searches every field with all case-insensitive terms and keeps notes without a download`() {
        assertThat(searchNotebook(listOf(passage), "ADA truth")).containsExactly(passage)
        assertThat(searchNotebook(listOf(passage), "journey letter")).containsExactly(passage)
        assertThat(searchNotebook(listOf(passage), "missing")).isEmpty()
        assertThat(searchNotebook(listOf(passage), "  ")).containsExactly(passage)
    }

    @Test fun `groups editions in first seen order regardless of duplicate titles or changed catalog metadata`() {
        val other = passage.copy(id = "two", identity = DocumentIdentity(contentHash = "different"))
        val renamed = passage.copy(id = "three", bookTitle = "Journey", identity = passage.identity.copy(metadataId = "new"))
        val legacy = passage.copy(id = "four", identity = DocumentIdentity(metadataId = "legacy"))
        val groups = notebookBooks(listOf(passage, other, renamed, legacy))
        assertThat(groups.values).containsExactly(listOf(passage, renamed), listOf(other), listOf(legacy)).inOrder()
    }
}
