package io.theficos.ereader.queue

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.metadata.MetadataBundle
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.ui.library.ReadingPlan
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class QueueStoreTest {
    @Test fun unavailableEditionKeepsItsOwnRetry() {
        val store = QueueStore(context, "")
        val one = request.copy(edition = edition)
        store.add(one)
        store.add(request.copy(id = "two", edition = edition.copy(url = "https://example.org/other")))
        val retry = one.copy(status = QueueStatus.UNAVAILABLE, edition = null, nextAttemptAt = 123)
        store.update(one, retry)
        val other = store.state.value.items.single { it.id == "two" }
        store.update(other, other.copy(status = QueueStatus.DOWNLOADING))
        assertThat(store.state.value.items).hasSize(2)
        assertThat(store.state.value.items).contains(retry)
    }

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val a = "a".repeat(32)
    private val b = "b".repeat(32)
    private val edition = QueueEdition("cat", "Books", "Two", "A", "https://example.org/two", catalogKey = "id")
    private val request = QueueItem("Two", "A", source = QueueSource.INSIGHTS, rationale = "Reason")
    private val document = Document(2, DocumentIdentity(contentHash = b), "Two", "A", "", "", null, 0)

    @Test fun awaitingImportSurvivesRestartRejectsStaleWorkerAndCanBeCancelled() {
        val queue = QueueStore(context, "A")
        queue.add(request)
        queue.awaitImport(request.id, listOf("9788898790586"))
        assertThat(queue.update(request, request.copy(status = QueueStatus.SEARCHING))).isFalse()
        val restored = QueueStore(context, "A")
        val item = restored.state.value.items.single()
        assertThat(item.status).isEqualTo(QueueStatus.AWAITING_IMPORT)
        assertThat(item.automatic).isFalse()
        assertThat(item.importIsbns).containsExactly("9788898790586")
        assertThat(QueueStore(context, "B").state.value.items).isEmpty()
        restored.retry(item.id)
        assertThat(restored.state.value.items.single().automatic).isTrue()
        assertThat(restored.state.value.items.single().importIsbns).isEmpty()
        assertThat(restored.matchImport(document, MetadataBundle("Two", "A"))).isFalse()
    }

    @Test fun editionIsbnWinsAndConflictsPreventTitleFallback() {
        val store = QueueStore(context, "")
        store.add(request)
        store.awaitImport(request.id, listOf("9780306406157"))
        assertThat(store.matchImport(document, MetadataBundle("Two", "A", isbn = "9788898790586"))).isFalse()
        assertThat(store.matchImport(document, MetadataBundle("Other", isbn = "0-306-40615-2"))).isTrue()
        val ready = store.state.value.items.single()
        assertThat(ready.status).isEqualTo(QueueStatus.READY)
        assertThat(ready.importIsbns).isEmpty()
        assertThat(ready.rationale).isEqualTo("Reason")
        assertThat(store.plan.value.queue).containsExactly(b)
    }

    @Test fun ambiguousOrIncompleteBookStaysPending() {
        val first = request.copy(title = "Jane Eyre", author = "Charlotte Brontë", status = QueueStatus.AWAITING_IMPORT)
        val state = QueueState(listOf(first))
        val meta = MetadataBundle("Jane  Eyre", "Bronte, Charlotte")
        assertThat(state.importMatch(meta)).isEqualTo(first)
        assertThat(state.importMatch(meta.copy(author = null))).isNull()
        assertThat(state.importMatch(meta.copy(author = "Other"))).isNull()
        assertThat(state.importMatch(meta.copy(title = "Jane Eyre II"))).isNull()
        assertThat(QueueState(listOf(first, first.copy(id = "other"))).importMatch(meta)).isNull()
    }

    @Before fun reset() {
        listOf("reading_queue", "reading_plans").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test fun legacyAndImportedListsPreserveSearchesCollectionsAndMissingHashesAcrossRestart() {
        val query = buildJsonObject {
            put("search", "one")
            put("sort", "Title")
            put("filter", "All books")
        }
        val legacy = ReadingPlan(listOf(a), mapOf("Next" to listOf(a)), listOf(query))
        val prefs = context.getSharedPreferences("reading_plans", Context.MODE_PRIVATE)
        prefs.edit().putString("", legacy.encode(true)).commit()
        val queue = QueueStore(context, "")
        assertThat(queue.state.value.items.single().hash).isEqualTo(a)
        queue.add(request.copy(edition = edition))
        val incoming = ReadingPlan(listOf(a, b), mapOf("Next" to listOf(b)))
        queue.merge(incoming, listOf(document))
        queue.merge(incoming, listOf(document))
        val restored = QueueStore(context, "")
        assertThat(restored.state.value.items.map { it.hash }).containsExactly(a, null, b).inOrder()
        assertThat(restored.state.value.items.last().title).isEqualTo(document.title)
        assertThat(restored.plan.value).isEqualTo(legacy.merge(incoming))
        assertThat(restored.plan.value.encode(true)).doesNotContain(edition.url)
        restored.first(restored.state.value.items.last().id)
        assertThat(restored.plan.value.queue).containsExactly(b, a).inOrder()
        // The last entry after reordering is the pending request, absent from the portable list.
        restored.remove(restored.state.value.items.single { it.hash == null }.id)
        assertThat(restored.plan.value.queue).containsExactly(b, a).inOrder()
        restored.remove(restored.state.value.items.single { it.hash == a }.id)
        val saved = ReadingPlan.decode(requireNotNull(prefs.getString("", null)))
        assertThat(saved.queue).containsExactly(b)
        assertThat(saved.collections["Next"]).containsExactly(a, b).inOrder()
        assertThat(saved.searches).containsExactly(query)
    }

    @Test fun settingsAndEditsAreIsolatedByOwnerAndRestartResumesInterruptedWork() {
        val queue = QueueStore(context, "A")
        queue.add(request)
        queue.setPaused(true)
        queue.setWifiOnly(true)
        val active = request.copy(status = QueueStatus.DOWNLOADING, edition = edition, progress = 42)
        assertThat(queue.update(request, active)).isTrue()
        assertThat(QueueStore(context, "B").state.value).isEqualTo(QueueState())
        assertThat(QueueStore(context, "").state.value).isEqualTo(QueueState())
        val restored = QueueStore(context, "A")
        assertThat(restored.state.value).isEqualTo(
            QueueState(listOf(active.copy(status = QueueStatus.PENDING)), paused = true, wifiOnly = true),
        )
    }

    @Test fun staleWorkerCannotReviveOrOverwriteUserChoicesAndWorkerWritesDoNotReschedule() {
        var signals = 0
        val removed = mutableListOf<String>()
        val queue = QueueStore(context, "", { signals++ }, { removed.add(it) })
        queue.add(request)
        val options = request.copy(status = QueueStatus.CHOOSE, candidates = listOf(edition))
        assertThat(queue.update(request, options)).isTrue()
        assertThat(signals).isEqualTo(1)
        queue.choose(request.id, edition.copy(catalogKey = "other"))
        assertThat(queue.state.value.items.single()).isEqualTo(options)
        queue.choose(request.id, edition)
        assertThat(queue.update(options, request)).isFalse()
        val chosen = queue.state.value.items.single()
        assertThat(chosen).isEqualTo(request.copy(edition = edition))
        queue.remove(request.id)
        assertThat(queue.update(chosen, chosen.copy(status = QueueStatus.DOWNLOADING))).isFalse()
        assertThat(removed).containsExactly(request.id)
        assertThat(signals).isEqualTo(3)
        assertThat(QueueStore(context, "").state.value.items).isEmpty()
    }

    @Test fun explicitCatalogChoiceResolvesRecommendationWithoutLosingItsOriginOrConflatingEditions() {
        val queue = QueueStore(context, "")
        queue.add(request)
        queue.add(QueueItem("  TWO ", "a"))
        val fromCatalog = QueueItem("Two", "A", edition = edition, source = QueueSource.CATALOG)
        queue.add(fromCatalog)
        queue.add(fromCatalog.copy(id = "again"))
        assertThat(queue.state.value.items.single()).isEqualTo(request.copy(edition = edition))
        queue.add(fromCatalog.copy(id = "different", edition = edition.copy(url = "https://example.org/other")))
        assertThat(queue.state.value.items).hasSize(2)
        assertThat(request.matchesRecommendation("Two", "B", null)).isFalse()
        assertThat(request.copy(hash = a).matchesRecommendation("Two", "A", b)).isFalse()
    }

    @Test fun duplicateContentKeepsOnlyOneEditionAfterWorkerAndManualImports() {
        val removed = mutableListOf<String>()
        val queue = QueueStore(context, "", onRemoved = { removed.add(it) })
        val book = QueueItem("Local edition", hash = b)
        queue.add(book)
        queue.add(request)
        assertThat(queue.update(request, request.copy(hash = b, status = QueueStatus.READY))).isTrue()
        assertThat(queue.state.value.items).containsExactly(book)
        assertThat(removed).containsExactly(request.id)
        queue.add(request)
        assertThat(queue.ready(request.id, document)).isTrue()
        assertThat(queue.state.value.items).containsExactly(book)
        assertThat(queue.plan.value.queue).containsExactly(b)
        assertThat(queue.ready("missing", document)).isFalse()
    }

    @Test fun unavailableRecommendationCanBeRetriedOrManuallyMatched() {
        val queue = QueueStore(context, "")
        queue.add(request.copy(
            edition = edition, status = QueueStatus.UNAVAILABLE, attempts = 4, nextAttemptAt = 5000,
        ))
        queue.retry(request.id)
        assertThat(queue.state.value.items.single()).isEqualTo(request.copy(wasUnavailable = true))
        assertThat(queue.ready(request.id, document)).isTrue()
        assertThat(queue.state.value.items.single().status).isEqualTo(QueueStatus.READY)
        assertThat(queue.plan.value.queue).containsExactly(b)
    }

    @Test fun aRemovedBookReturnsToItsPlaceUnlessItWasAddedAgain() {
        val store = QueueStore(context, "")
        val first = request.copy(id = "one", title = "One")
        val running = request.copy(id = "two", status = QueueStatus.DOWNLOADING)
        val last = request.copy(id = "three", title = "Three")
        listOf(first, running, last).forEach(store::add)
        val items = store.state.value.items
        val index = items.indexOfFirst { it.id == "two" }

        store.remove("two")
        store.restore(items[index], index)
        assertThat(store.state.value.items).isEqualTo(items.map { if (it.id == "two") it.copy(status = QueueStatus.PENDING) else it })

        store.restore(items[index], index)
        assertThat(store.state.value.items).hasSize(3)
    }
}
