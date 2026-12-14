package io.theficos.ereader.queue

import io.theficos.ereader.core.model.Document
import io.theficos.ereader.data.opds.BookDownloadException
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal val QueueItem.automatic: Boolean
    get() = status !in setOf(QueueStatus.READY, QueueStatus.CHOOSE, QueueStatus.FAILED, QueueStatus.AWAITING_IMPORT)

internal fun QueueItem.afterFailure(error: Exception, now: Long): QueueItem {
    val code = (error as? BookDownloadException)?.statusCode
    val absent = code == 404 || code == 410 || error is QueueCatalogChanged
    val transient = error is IOException && error !is InvalidDownloadedEpub &&
        (code == null || code == 408 || code == 429 || code >= 500)
    return when {
        absent -> unavailable(now)
        transient -> copy(
            status = QueueStatus.WAITING, attempts = (attempts + 1).coerceAtMost(10),
            nextAttemptAt = now + TimeUnit.MINUTES.toMillis(1L shl attempts.coerceIn(0, 9)),
        )
        else -> copy(
            status = QueueStatus.FAILED, progress = null, nextAttemptAt = 0,
            protectedEpub = error is InvalidDownloadedEpub && error.protectedEpub,
        )
    }
}

private fun QueueItem.unavailable(now: Long) = copy(
    status = QueueStatus.UNAVAILABLE, wasUnavailable = true, attempts = 0,
    progress = null, nextAttemptAt = now + TimeUnit.DAYS.toMillis(1),
    // A vanished acquisition is resolved again by title, including across catalog changes.
    edition = null,
)

/** A work attempt owns only its current snapshot. Never overwrite a reader's newer choice. */
internal class QueueProcessor(
    private val store: QueueStore,
    private val allowed: () -> Boolean,
    private val search: suspend (QueueItem) -> SearchResult,
    private val download: suspend (QueueItem, (Long, Long) -> Unit) -> Document,
    private val notify: (Document) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun process(start: QueueItem) {
        if (!start.automatic || start.nextAttemptAt > now() || !allowed()) return
        var item = start
        fun valid() = allowed() && !store.state.value.paused && item in store.state.value.items
        fun advance(next: QueueItem): Boolean {
            if (!valid() || (next != item && !store.update(item, next))) return false
            item = next
            return valid()
        }
        try {
            if (item.edition == null) {
                if (!advance(item.copy(status = QueueStatus.SEARCHING, nextAttemptAt = 0))) return
                val result = search(item)
                currentCoroutineContext().ensureActive()
                val choices = result.candidates
                if (choices.isEmpty()) {
                    if (result.incomplete) throw IOException("Catalog temporarily unavailable")
                    advance(item.unavailable(now()))
                    return
                }
                if (choices.size > 1 || result.confirm) {
                    advance(item.copy(status = QueueStatus.CHOOSE, candidates = choices, attempts = 0))
                    return
                }
                if (!advance(item.copy(edition = choices.single()))) return
            }
            if (!advance(item.copy(status = QueueStatus.DOWNLOADING, nextAttemptAt = 0))) return
            val book = download(item) { sent, total ->
                if (!valid()) throw CancellationException("Queue request changed")
                val percent = if (total > 0) (sent.toDouble() * 100 / total).toInt().coerceIn(0, 99) else null
                if (percent != item.progress && !advance(item.copy(progress = percent))) {
                    throw CancellationException("Queue request changed")
                }
            }
            currentCoroutineContext().ensureActive()
            val hash = book.identity.contentHash ?: throw InvalidDownloadedEpub()
            val ready = item.copy(
                title = book.title, author = book.author, hash = hash, status = QueueStatus.READY,
                candidates = emptyList(), progress = null, attempts = 0, nextAttemptAt = 0,
            )
            if (advance(ready) && ready.wasUnavailable) notify(book)
        } catch (cancelled: CancellationException) {
            store.update(item, item.copy(status = QueueStatus.PENDING))
            throw cancelled
        } catch (error: Exception) {
            if (item.status != QueueStatus.READY) advance(item.afterFailure(error, now()))
        }
    }
}
