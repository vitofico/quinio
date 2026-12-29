package io.theficos.ereader.queue

import android.content.Context
import io.theficos.ereader.core.metadata.MetadataBundle
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.ui.library.ReadingPlan
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val spaces = Regex("\\s+")
private fun String?.normalized() = orEmpty().trim().lowercase().replace(spaces, " ")

internal fun QueueItem.matchesRecommendation(title: String, author: String?, hash: String?): Boolean {
    if (this.hash != null && hash != null) return this.hash.equals(hash, ignoreCase = true)
    return title.isNotBlank() && this.title.normalized() == title.normalized() &&
        this.author.normalized() == author.normalized()
}

private fun QueueItem.matches(other: QueueItem): Boolean {
    if (id == other.id) return true
    if (hash != null && other.hash != null) return hash.equals(other.hash, ignoreCase = true)
    if (edition != null && other.edition != null) {
        return edition.catalogKey == other.edition.catalogKey && edition.url == other.edition.url
    }
    // Never conflate two explicit editions solely because the title matches.
    if ((hash != null || edition != null) && (other.hash != null || other.edition != null)) return false
    return matchesRecommendation(other.title, other.author, other.hash)
}

/** Work that was under way when it was put aside starts again: nothing is running for it any more. */
private fun QueueItem.interrupted() = when (status) {
    QueueStatus.DOWNLOADING, QueueStatus.SEARCHING -> copy(status = QueueStatus.PENDING)
    else -> this
}

private fun QueueItem.restart(target: QueueEdition?) = copy(
    status = QueueStatus.PENDING, protectedEpub = false, importIsbns = emptyList(), edition = target, candidates = emptyList(),
    progress = null, attempts = 0, nextAttemptAt = 0,
    wasUnavailable = wasUnavailable || status == QueueStatus.UNAVAILABLE,
)

/**
 * A single store per owner is shared by the UI and worker. Keep the portable v1 reading
 * plan independent of local work: neither links nor credentials belong in exports.
 */
internal class QueueStore(
    context: Context,
    val owner: String,
    private val onChanged: () -> Unit = {},
    private val onRemoved: (String) -> Unit = {},
) {
    private val plans = context.applicationContext.getSharedPreferences("reading_plans", Context.MODE_PRIVATE)
    private val work = context.applicationContext.getSharedPreferences("reading_queue", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val currentPlan = MutableStateFlow(
        plans.getString(owner, null)?.let { runCatching { ReadingPlan.decode(it) }.getOrNull() } ?: ReadingPlan(),
    )
    val plan: StateFlow<ReadingPlan> = currentPlan.asStateFlow()
    private val current = MutableStateFlow(load())
    val state: StateFlow<QueueState> = current.asStateFlow()

    init {
        // Repair the portable projection if the process died between preference writes.
        savePlan(currentPlan.value.copy(queue = current.value.items.mapNotNull { it.hash }))
    }

    private fun load(): QueueState {
        val saved = work.getString(owner, null)?.let { runCatching { json.decodeFromString<QueueState>(it) }.getOrNull() }
            ?: return QueueState(currentPlan.value.queue.map { imported(it, null) })
        return saved.copy(items = saved.items.map(QueueItem::interrupted))
    }

    private fun imported(hash: String, book: Document?) = QueueItem(
        title = book?.title.orEmpty(), author = book?.author, hash = hash,
        id = UUID.nameUUIDFromBytes("$owner:$hash".toByteArray()).toString(),
    )

    private fun savePlan(next: ReadingPlan) {
        if (next != currentPlan.value) {
            plans.edit().putString(owner, next.encode(includeSearches = true)).apply()
            currentPlan.value = next
        }
    }

    // Serialize the read/modify/write, then call scheduling and cleanup outside our lock.
    private fun change(
        schedule: Boolean = true,
        save: Boolean = true,
        importedPlan: ReadingPlan? = null,
        edit: (QueueState) -> QueueState,
    ): Boolean {
        val removed = synchronized(lock) {
            val old = current.value
            val next = edit(old)
            val portable = importedPlan?.let { currentPlan.value.merge(it) } ?: currentPlan.value
            if (next == old && portable == currentPlan.value) return false
            if (save || next.items.size != old.items.size) {
                work.edit().putString(owner, json.encodeToString(next)).apply()
                savePlan(portable.copy(queue = next.items.mapNotNull { it.hash }))
            }
            current.value = next
            // Manual EPUB imports also retire any partial transfer for the same row.
            if (old.items.size == next.items.size && old.items.count { it.hash != null } ==
                next.items.count { it.hash != null }) emptyList() else {
                val remaining = next.items.associateBy { it.id }
                old.items.filter { row ->
                    row.id !in remaining || (row.hash == null && remaining[row.id]?.hash != null)
                }.map { it.id }
            }
        }
        removed.forEach(onRemoved)
        if (schedule) onChanged()
        return true
    }

    fun merge(plan: ReadingPlan, books: List<Document>) {
        val documents = books.associateBy { it.identity.contentHash }
        change(importedPlan = plan) { old ->
            val known = old.items.mapNotNullTo(hashSetOf()) { it.hash }
            old.copy(items = old.items + plan.queue.filter(known::add).map { imported(it, documents[it]) })
        }
    }

    fun add(item: QueueItem) {
        change { old ->
            val existing = old.items.firstOrNull { it.matches(item) }
                ?: return@change old.copy(items = old.items + item)
            // An explicit choice resolves an existing request without losing its position or origin.
            when {
                existing.hash != null -> old
                item.hash != null -> old.replace(existing, item.copy(
                    id = existing.id, rationale = existing.rationale ?: item.rationale, source = existing.source,
                ))
                existing.edition == null && item.edition != null -> old.replace(existing, existing.restart(item.edition))
                else -> old
            }
        }
    }

    fun remove(id: String) {
        change { old -> old.copy(items = old.items.filterNot { it.id == id }) }
    }

    /** Undoes [remove], unless the same book was added again since. */
    fun restore(item: QueueItem, index: Int) {
        change { old ->
            if (old.items.any { it.matches(item) }) old
            else old.copy(items = old.items.toMutableList().apply { add(index.coerceIn(0, size), item.interrupted()) })
        }
    }

    fun first(id: String) {
        change { old ->
            val item = old.items.find { it.id == id } ?: return@change old
            old.copy(items = listOf(item) + (old.items - item))
        }
    }

    fun awaitImport(id: String, isbns: List<String>) {
        change { old ->
            val item = old.items.find { it.id == id && it.hash == null } ?: return@change old
            old.replace(item, item.copy(
                status = QueueStatus.AWAITING_IMPORT, importIsbns = isbns,
                progress = null, attempts = 0, nextAttemptAt = 0, protectedEpub = false,
            ))
        }
    }

    fun retry(id: String) {
        change { old ->
            val item = old.items.find { it.id == id && it.hash == null } ?: return@change old
            val searchAgain = item.status == QueueStatus.UNAVAILABLE && item.source != QueueSource.CATALOG
            old.replace(item, item.restart(if (searchAgain) null else item.edition))
        }
    }

    fun choose(id: String, edition: QueueEdition) {
        change { old ->
            val item = old.items.find { it.id == id && edition in it.candidates } ?: return@change old
            old.replace(item, item.restart(edition))
        }
    }

    fun ready(id: String, book: Document): Boolean = change { old ->
        val item = old.items.find { it.id == id && it.hash == null } ?: return@change old
        old.complete(item, book)
    }

    fun matchImport(book: Document, metadata: MetadataBundle, target: String? = null): Boolean = change { old ->
        val item = old.importMatch(metadata) ?: return@change old
        if (target != null && item.id != target) return@change old
        old.complete(item, book)
    }

    private fun QueueState.complete(item: QueueItem, book: Document): QueueState {
        val hash = book.identity.contentHash ?: return this
        return replace(item, item.copy(
            title = book.title, author = book.author, hash = hash, status = QueueStatus.READY, protectedEpub = false,
            edition = null, candidates = emptyList(), progress = null, attempts = 0, nextAttemptAt = 0,
            importIsbns = emptyList(),
        ))
    }

    fun setPaused(value: Boolean) { change { it.copy(paused = value) } }
    fun setWifiOnly(value: Boolean) { change { it.copy(wifiOnly = value) } }

    /** Stale worker results must not resurrect removed rows or overwrite an explicit choice. */
    fun update(expected: QueueItem, next: QueueItem): Boolean {
        require(expected.id == next.id)
        // A download reports every percent: show it, and save it with the next change of state.
        val progressOnly = expected.copy(progress = next.progress) == next
        return change(schedule = false, save = !progressOnly) { old ->
            if (expected !in old.items) old else old.replace(expected, next)
        }
    }

    private fun QueueState.replace(expected: QueueItem, next: QueueItem): QueueState {
        // Losing an acquisition during retry doesn't make two editions the same request.
        val duplicate = (next.hash != null || next.edition != null) && items.any {
            it.id != expected.id && (it.hash != null || it.edition != null) && it.matches(next)
        }
        if (duplicate) return copy(items = items - expected)
        return copy(items = items.map { if (it.id == expected.id) next else it })
    }
}
