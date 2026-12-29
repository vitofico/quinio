package io.theficos.ereader.reader

import io.theficos.ereader.core.model.Progress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url

class ProgressTracker(
    private val save: suspend (Progress) -> Unit,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = 1_000L,
    private val writeScope: CoroutineScope = scope,
    private val afterCommit: () -> Unit = {},
    private val onSaveError: (Exception) -> Unit = {},
    private val observeAnchor: suspend (Locator) -> Locator? = { null },
) {
    private val writes = Mutex()
    private val pending = MutableStateFlow<Pending?>(null)
    private var collectJob: Job? = null
    private var debounceJob: Job? = null
    private var observationJob: Job? = null
    private var documentId: Long = -1L
    private var lastSpineHref: Url? = null
    private var stickyFinishedAt: Long? = null

    fun attach(
        documentId: Long,
        locatorUpdates: Flow<Locator>? = null,
        lastSpineHref: Url?,
        initialFinishedAt: Long?,
    ) {
        this.documentId = documentId
        this.lastSpineHref = lastSpineHref
        this.stickyFinishedAt = initialFinishedAt
        if (locatorUpdates != null) collectJob = scope.launch { locatorUpdates.collect { record(it) } }
    }

    /**
     * Accept the locator synchronously. A lifecycle pause may be the very next main-thread event.
     * A [jump] is saved like a page turn, but arriving at the end that way does not finish the book.
     */
    fun record(locator: Locator, jump: Boolean = false) {
        if (documentId < 0) return
        val update = Pending(locator, nowMs(), jump)
        pending.value = update
        observationJob?.cancel()
        observationJob = scope.launch {
            val anchor = try {
                observeAnchor(locator)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (anchor != null) pending.compareAndSet(update, update.refined(resizeAnchor(locator, anchor)))
        }
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(debounceMs)
            // Once started, a Room write must survive another gesture and ViewModel disposal.
            launchWrite(sync = false)
        }
    }

    fun flushForSync() {
        debounceJob?.cancel()
        launchWrite(sync = true)
    }

    fun detach() {
        collectJob?.cancel()
        observationJob?.cancel()
        debounceJob?.cancel()
        if (pending.value != null) launchWrite(sync = true)
    }

    private var needsSync = false

    private fun launchWrite(sync: Boolean) {
        writeScope.launch {
            // Retry short-lived storage failures with the latest uncommitted position.
            for (attempt in 0..2) {
                try {
                    writes.withLock {
                        pending.value?.let { savePosition(it) }
                        if (sync && needsSync) {
                            afterCommit()
                            needsSync = false
                        }
                    }
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (attempt == 2) onSaveError(failure)
                    else delay(250L shl attempt)
                }
            }
        }
    }

    private suspend fun savePosition(p: Pending) {
        val finishedAt = stickyFinishedAt ?: p.timestampMs.takeIf { !p.jump && atEnd(p.locator) }
        save(Progress(
            documentId = documentId,
            locator = serialize(p.locator),
            percent = (p.locator.locations.totalProgression
                ?: p.locator.locations.progression
                ?: 0.0).coerceIn(0.0, 1.0),
            updatedAt = p.timestampMs,
            finishedAt = finishedAt,
        ))
        stickyFinishedAt = finishedAt
        needsSync = true
        // A late anchor is a refinement of this turn, never a new edit.
        while (true) {
            val latest = pending.value ?: break
            if (latest.turn !== p.turn || pending.compareAndSet(latest, null)) break
        }
    }

    /** Whether reading on at [locator] finishes the book, which has not been finished before. */
    fun wouldFinish(locator: Locator): Boolean = stickyFinishedAt == null && atEnd(locator)

    private fun atEnd(locator: Locator): Boolean {
        val total = locator.locations.totalProgression
        if (total != null && total >= FINISHED_TOTAL_THRESHOLD) return true
        val prog = locator.locations.progression
        val last = lastSpineHref
        return last != null && locator.href == last && prog != null && prog >= FINISHED_LAST_RESOURCE_THRESHOLD
    }

    private class Pending(val locator: Locator, val timestampMs: Long, val jump: Boolean, val turn: Any = Any()) {
        fun refined(anchor: Locator) = Pending(anchor, timestampMs, jump, turn)
    }

    companion object {
        private const val FINISHED_TOTAL_THRESHOLD = 0.98
        private const val FINISHED_LAST_RESOURCE_THRESHOLD = 0.99

        /** Encodes a Readium [Locator] as a JSON string for persistence and (Phase 2) sync. */
        fun serialize(locator: Locator): String =
            locator.toJSON().toString()

        /**
         * Returns a [Locator] reconstituted from a previously-[serialize]d string, or `null` if
         * the input is the Phase 1 legacy format, malformed JSON, or otherwise un-parseable.
         */
        fun parseOrNull(raw: String): Locator? = try {
            val json = JSONObject(raw)
            // Legacy Phase 1 stub wrote {"href":..., "percent":...} — no "locations" object.
            if (json.has("percent") && !json.has("locations")) null
            else Locator.fromJSON(json)
        } catch (_: Throwable) {
            null
        }
    }
}
