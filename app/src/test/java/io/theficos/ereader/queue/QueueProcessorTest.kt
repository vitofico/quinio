package io.theficos.ereader.queue

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.opds.BookDownloadException
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class QueueProcessorTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val store = QueueStore(context, UUID.randomUUID().toString())
    private val item = QueueItem("One", "Author", source = QueueSource.INSIGHTS)
    private val edition = QueueEdition("cat", "Catalog", "One", "Author", "https://example.org/1", catalogKey = "key")
    private val book = Document(2, DocumentIdentity(contentHash = "a".repeat(32)), "One", "Author", "", "", null, 0)
    private var time = 10L
    private var notified = 0
    private var found = SearchResult(listOf(edition))
    private var searches = 0
    private val current get() = store.state.value.items.single()

    private fun processor(fetch: suspend (QueueItem, (Long, Long) -> Unit) -> Document = { _, _ -> book }) =
        QueueProcessor(store, { true }, { searches++; found }, fetch, { notified++ }, { time })

    @Test fun protectedDownloadStopsUntilReaderChoosesAnotherCopy() = runTest {
        store.add(item)
        processor { _, _ -> throw InvalidDownloadedEpub(protectedEpub = true) }.process(current)
        assertThat(current.status).isEqualTo(QueueStatus.FAILED)
        assertThat(current.protectedEpub).isTrue()
        processor().process(current)
        assertThat(current.hash).isNull()
        store.retry(item.id)
        assertThat(current.protectedEpub).isFalse()
    }

    @Test fun downloadPercentIsShownWithoutSavingTheQueueEachTime() = runTest {
        store.add(item)
        val prefs = context.getSharedPreferences("reading_queue", Context.MODE_PRIVATE)
        val shown = mutableListOf<Int?>()
        val saved = mutableSetOf<String?>()
        processor { _, report ->
            for (sent in 1L..99L) {
                report(sent, 100)
                shown += current.progress
                saved += prefs.getString(store.owner, null)
            }
            book
        }.process(current)
        assertThat(shown).isEqualTo((1..99).toList())
        assertThat(saved).hasSize(1)
        assertThat(QueueStore(context, store.owner).state.value).isEqualTo(store.state.value)
        assertThat(current.status).isEqualTo(QueueStatus.READY)
    }

    @Test fun missingThenAvailableNotifiesOnceAfterDailyCheck() = runTest {
        store.add(item)
        found = SearchResult(emptyList())
        processor().process(current)
        assertThat(current.status).isEqualTo(QueueStatus.UNAVAILABLE)
        found = SearchResult(listOf(edition))
        processor().process(current)
        assertThat(searches).isEqualTo(1)
        time += 86_400_000
        processor().process(current)
        processor().process(current)
        assertThat(current.hash).isEqualTo(book.identity.contentHash)
        assertThat(notified).isEqualTo(1)
    }

    @Test fun ambiguousChoiceRequiresActionEvenWhenOnlyOneCandidate() = runTest {
        store.add(item)
        found = SearchResult(listOf(edition), confirm = true)
        processor().process(current)
        assertThat(current.status).isEqualTo(QueueStatus.CHOOSE)
        store.choose(item.id, edition)
        processor().process(current)
        assertThat(current.status).isEqualTo(QueueStatus.READY)
        assertThat(searches).isEqualTo(1)
        assertThat(notified).isEqualTo(0)
    }

    @Test fun transientFailureKeepsEditionAndProgressAndRetriesWithoutNewSearch() = runTest {
        store.add(item)
        processor { _, report -> report(5, 10); throw IOException() }.process(current)
        assertThat(current.progress).isEqualTo(50)
        assertThat(current.status).isEqualTo(QueueStatus.WAITING)
        time = current.nextAttemptAt
        processor().process(current)
        assertThat(current.status).isEqualTo(QueueStatus.READY)
        assertThat(searches).isEqualTo(1)
    }

    @Test fun pausedOrRemovedRequestsDoNotResumeOrNotify() = runTest {
        store.add(item)
        store.setPaused(true)
        processor().process(current)
        assertThat(searches).isEqualTo(0)
        store.setPaused(false)
        processor { row, _ -> store.remove(row.id); book }.process(current)
        assertThat(store.state.value.items).isEmpty()
        assertThat(notified).isEqualTo(0)
    }

    @Test fun cancellationRemainsResumableAndPermanentFailureRequiresManualRetry() = runTest {
        store.add(item.copy(edition = edition))
        try {
            processor { _, _ -> throw CancellationException() }.process(current)
            error("Expected cancellation")
        } catch (_: CancellationException) { }
        assertThat(current.status).isEqualTo(QueueStatus.PENDING)
        processor { _, _ -> throw BookDownloadException(403) }.process(current)
        assertThat(current.status).isEqualTo(QueueStatus.FAILED)
        assertThat(current.automatic).isFalse()
        store.retry(item.id)
        processor().process(current)
        assertThat(current.status).isEqualTo(QueueStatus.READY)
    }

    @Test fun missingCatalogLinkIsResolvedAgainByTitle() = runTest {
        store.add(item.copy(edition = edition, source = QueueSource.CATALOG))
        processor { _, _ -> throw BookDownloadException(404) }.process(current)
        assertThat(current.status).isEqualTo(QueueStatus.UNAVAILABLE)
        assertThat(current.edition).isNull()
        time = current.nextAttemptAt
        found = SearchResult(listOf(edition.copy(url = "https://example.org/replacement")))
        processor().process(current)
        assertThat(searches).isEqualTo(1)
        assertThat(current.status).isEqualTo(QueueStatus.READY)
    }

    @Test fun incompleteSearchIsNotMistakenForAbsence() = runTest {
        store.add(item)
        found = SearchResult(emptyList(), incomplete = true)
        processor().process(current)
        assertThat(current.status).isEqualTo(QueueStatus.WAITING)
        assertThat(current.wasUnavailable).isFalse()
    }
}
