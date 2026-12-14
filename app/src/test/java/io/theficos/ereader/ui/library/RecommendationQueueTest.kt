package io.theficos.ereader.ui.library

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.ai.BookRecDto
import io.theficos.ereader.queue.QueueSource
import io.theficos.ereader.queue.QueueStatus
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecommendationQueueTest {
    @get:Rule val folder = TemporaryFolder()

    private val identity = DocumentIdentity(metadataId = "edition", contentHash = "a".repeat(64))
    private val rec = BookRecDto(
        title = "The Sea", author = "A. Writer", rationale = "  You liked the first volume. ",
        sourceType = "in_library", identity = identity,
    )

    private fun book() = Document(
        id = 1L, identity = identity, title = rec.title, author = rec.author,
        localPath = folder.newFile().absolutePath, downloadUrl = "", coverPath = null, downloadedAt = 0,
    )

    @Test fun matchingLocalEditionIsReadyAndKeepsItsRecommendation() {
        val item = rec.recommendation(listOf(book())).toQueueItem()
        assertThat(item.hash).isEqualTo(identity.contentHash)
        assertThat(item.status).isEqualTo(QueueStatus.READY)
        assertThat(item.source).isEqualTo(QueueSource.INSIGHTS)
        assertThat(item.rationale).isEqualTo("You liked the first volume.")
    }

    @Test fun remoteOrMissingEditionIsSearchedEvenWhenMetadataMatchesAnotherEdition() {
        val other = book().copy(identity = identity.copy(contentHash = "b".repeat(64)))
        val missing = book().copy(localPath = "")
        for (books in listOf(emptyList(), listOf(other), listOf(missing))) {
            val item = rec.recommendation(books).toQueueItem()
            assertThat(item.hash).isNull()
            assertThat(item.status).isEqualTo(QueueStatus.PENDING)
        }
    }

    @Test fun externalRecommendationsSearchByTitleAndAuthorAndNeverDownloadTheSourcePage() {
        for (source in listOf("discovery_openlibrary", "ai_suggested")) {
            val suggestion = rec.copy(sourceType = source, sourceUrl = "https://example.org/book")
            val item = suggestion.recommendation(listOf(book())).toQueueItem()
            assertThat(item.hash).isNull()
            assertThat(item.edition).isNull()
            assertThat(item.status).isEqualTo(QueueStatus.PENDING)
            assertThat(item.title).isEqualTo(rec.title)
            assertThat(item.author).isEqualTo(rec.author)
        }
    }
}
