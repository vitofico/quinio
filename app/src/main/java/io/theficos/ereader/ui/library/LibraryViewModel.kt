package io.theficos.ereader.ui.library

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.data.ai.BookDetails
import io.theficos.ereader.data.ai.shownWith
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.ProgressRepository
import io.theficos.ereader.data.sync.SyncEnqueuer
import io.theficos.ereader.data.sync.SyncOrchestrator
import io.theficos.ereader.data.sync.SyncResult
import io.theficos.ereader.queue.searchWords
import io.theficos.ereader.ui.UiText
import io.theficos.ereader.ui.alphabetical
import io.theficos.ereader.ui.failureMessage
import io.theficos.ereader.data.local.db.LibrarySyncState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

sealed interface LibraryEvent {
    data class RestartFailed(val pending: PendingRestart) : LibraryEvent
    data object CopyKept : LibraryEvent
    data class RestoreFinished(val summary: io.theficos.ereader.domain.restore.RestoreSummary) : LibraryEvent
    data class RestoreFailed(val message: UiText) : LibraryEvent
}

data class PendingRestart(
    val document: Document, val owner: String, val timestamp: Long, val remove: Boolean,
)

class LibraryViewModel(
    private val docs: DocumentRepository,
    private val progress: ProgressRepository,
    private val syncOrchestrator: SyncOrchestrator,
    private val booksDir: File,
    private val libraryPreferencesStore: LibraryPreferencesStore,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val syncEnqueuer: (Context) -> Unit = { SyncEnqueuer.enqueue(it, expedited = true, replaceExisting = true) },
    private val credentialStore: io.theficos.ereader.auth.CalibreCredentialStore? = null,
    private val restoreInProgress: (suspend ((Int, Int) -> Unit) -> io.theficos.ereader.domain.restore.RestoreSummary)? = null,
    private val sharedStates: Flow<Map<String, LibrarySyncState>> = flowOf(emptyMap()),
    private val readd: suspend (Long) -> Unit = {},
    private val serverConnected: () -> Boolean = { credentialStore?.getAccount() != null },
    /** Found and tidied details by book id, shown on the shelf over the book's own. */
    private val shownDetails: Flow<Map<Long, BookDetails>> = flowOf(emptyMap()),
) : ViewModel() {

    val sort: StateFlow<LibrarySort> = libraryPreferencesStore.flow
        .map { it.sort }
        .stateIn(viewModelScope, SharingStarted.Eagerly, libraryPreferencesStore.flow.value.sort)

    val showAbandoned: StateFlow<Boolean> = libraryPreferencesStore.flow
        .map { it.showAbandoned }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            libraryPreferencesStore.flow.value.showAbandoned,
        )

    val showFinished: StateFlow<Boolean> = libraryPreferencesStore.flow
        .map { it.showFinished }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            libraryPreferencesStore.flow.value.showFinished,
        )

    val recentLimit = libraryPreferencesStore.flow.map { it.recentLimit }
        .stateIn(viewModelScope, SharingStarted.Eagerly, libraryPreferencesStore.flow.value.recentLimit)

    fun setRecentLimit(limit: Int) = libraryPreferencesStore.updateRecentLimit(limit)

    fun setSort(next: LibrarySort) = libraryPreferencesStore.updateSort(next)

    fun toggleShowAbandoned() =
        libraryPreferencesStore.updateShowAbandoned(!libraryPreferencesStore.flow.value.showAbandoned)

    fun toggleShowFinished() =
        libraryPreferencesStore.updateShowFinished(!libraryPreferencesStore.flow.value.showFinished)

    /** Turns off the filters that hide books. */
    fun showHidden() {
        libraryPreferencesStore.updateShowAbandoned(true)
        libraryPreferencesStore.updateShowFinished(true)
    }

    private val _query = kotlinx.coroutines.flow.MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    fun setQuery(next: String) { _query.value = next }

    /** Null until Room first answers, so nothing mistakes "not loaded yet" for an empty shelf. */
    private val rows: StateFlow<List<LibraryRow>?> =
        combine(docs.observeLibrary(), progress.observeAll(), shownDetails, sharedStates) {
                documents, positions, details, states ->
                documents.map { d ->
                    val p = positions[d.id]
                    LibraryRow(
                        document = d,
                        sharing = d.identity.contentHash?.let(states::get),
                        found = details[d.id],
                        percent = p?.percent ?: 0.0,
                        progressUpdatedAt = p?.updatedAt ?: 0L,
                        finishedAt = p?.finishedAt,
                        abandonedAt = p?.abandonedAt,
                    )
                }
            }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /**
     * The shelf as shown: sorted, filtered and searched. Null while the library
     * is still loading, which the screen draws as nothing rather than as the
     * empty-shelf message.
     */
    val shelf: StateFlow<LibraryShelf?> = shelfFlow(rows, libraryPreferencesStore.flow, _query)
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun readdToLibrary(documentId: Long) {
        viewModelScope.launch { readd(documentId) }
    }

    val recent: StateFlow<List<LibraryRow>> = rows
        .combine(recentLimit) { list, limit ->
            list.orEmpty()
                // pr-δ: abandoned books never re-surface on Continue Reading.
                .filter { it.percent > 0.0001 && it.finishedAt == null && it.abandonedAt == null }
                .sortedByDescending { it.progressUpdatedAt }
                .take(limit)
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * "Continue your series" candidates for the library home shelf. Reactive —
     * re-emits when any `documents` or `progress` row changes.
     *
     * Pure local Room query, no AI, no server call. See PR8.
     */
    val seriesContinuationCandidates: StateFlow<List<Document>> =
        docs.observeSeriesContinuationCandidates()
            .combine(shownDetails) { books, details -> books.map { it.shownWith(details[it.id]) } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _events = MutableSharedFlow<LibraryEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<LibraryEvent> = _events.asSharedFlow()

    /**
     * True only for a SERVER-BACKED account. An OPDS-only catalog has no
     * quinio-server behind it, so the empty-state restore prompt it gates could
     * never succeed: the use case throws "baseUrl not configured" on its first
     * statement. See issue #101.
     */
    private val connected: StateFlow<Boolean> =
        (credentialStore?.accountFlow?.map { it != null }
            ?: flowOf(false))
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                credentialStore?.accountFlow?.value != null,
            )

    /**
     * True only when the library is empty AND an account is connected — the
     * one situation where the empty-state "Restore in-progress books" prompt
     * is worth surfacing (reconnected on a new/wiped device).
     */
    val canRestore: StateFlow<Boolean> =
        combine(rows, connected) { r, conn -> conn && r != null && r.isEmpty() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _restoreRunning = kotlinx.coroutines.flow.MutableStateFlow(false)
    val restoreRunning: StateFlow<Boolean> = _restoreRunning.asStateFlow()

    private val _restoreProgress =
        kotlinx.coroutines.flow.MutableStateFlow<io.theficos.ereader.domain.restore.RestoreProgress?>(null)
    val restoreProgress: StateFlow<io.theficos.ereader.domain.restore.RestoreProgress?> =
        _restoreProgress.asStateFlow()

    fun restoreInProgressBooks() {
        val restore = restoreInProgress ?: return
        if (_restoreRunning.value) return
        _restoreRunning.value = true
        viewModelScope.launch {
            try {
                _events.tryEmit(
                    LibraryEvent.RestoreFinished(
                        restore { done, total ->
                            _restoreProgress.value =
                                io.theficos.ereader.domain.restore.RestoreProgress(done, total)
                        },
                    ),
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                _events.tryEmit(LibraryEvent.RestoreFailed(failureMessage(t)))
            } finally {
                _restoreRunning.value = false
                _restoreProgress.value = null
            }
        }
    }

    fun delete(document: Document) {
        viewModelScope.launch { if (!docs.delete(document)) _events.tryEmit(LibraryEvent.CopyKept) }
    }

    fun markAbandoned(document: Document) {
        viewModelScope.launch { progress.markAbandoned(document.id, nowMillis()) }
    }

    fun unmarkAbandoned(document: Document) {
        viewModelScope.launch { progress.unmarkAbandoned(document.id, nowMillis()) }
    }

    suspend fun restart(document: Document, alsoDeleteFile: Boolean): Boolean {
        val pinned = progress.forCurrentOwner()
        val (owner, timestamp) = pinned.resetForDocument(document.id, nowMillis())
        val pending = PendingRestart(document, owner, timestamp, alsoDeleteFile)
        // A visible guest position remains private even after sign-in.
        val local = owner.isEmpty() && (!serverConnected() || pinned.currentScope().isNotEmpty())
        return completeRestart(pending, local)
    }

    fun retry(pending: PendingRestart) {
        viewModelScope.launch { completeRestart(pending, local = false) }
    }

    // Retry the same reset without writing a new reset over a subsequent reading session.
    internal suspend fun completeRestart(pending: PendingRestart, local: Boolean): Boolean {
        val (document, owner, timestamp, remove) = pending
        if (!local && (progress.currentScope() != owner || !serverConnected())) {
            if (remove) _events.tryEmit(LibraryEvent.CopyKept)
            return false
        }
        if (!local && syncOrchestrator.runOnce() !is SyncResult.Success) {
            _events.tryEmit(LibraryEvent.RestartFailed(pending))
            return false
        }
        if (remove && ((!local && owner != progress.currentScope()) ||
                docs.findById(document.id)?.let {
                    it.identity == document.identity && it.localPath == document.localPath &&
                        it.downloadedAt == document.downloadedAt
                } != true || !docs.deleteAfterReset(document, owner, timestamp, local))) {
            _events.tryEmit(LibraryEvent.CopyKept)
        }
        return true
    }

    /**
     * Fire-and-forget wrapper for the UI. Schedules a WorkManager retry on
     * failure so the dirty row eventually drains.
     */
    fun restartFromUi(document: Document, alsoDeleteFile: Boolean, context: Context) {
        viewModelScope.launch {
            if (!restart(document, alsoDeleteFile)) {
                syncEnqueuer(context)
            }
        }
    }

}

/**
 * [hiddenCount] is how many books the filters left out, so the screen can tell
 * "every book is filtered out" from an empty library and keep the filter menu
 * reachable.
 */
data class LibraryShelf(
    val books: List<LibraryRow>,
    val hiddenCount: Int,
)

/**
 * [document] is the book as stored, for every action on it; [shown] is how the shelf draws it,
 * with the [found] details and cover, if any, over the book's own.
 */
data class LibraryRow(
    val document: Document,
    val percent: Double,
    val progressUpdatedAt: Long,
    val finishedAt: Long? = null,
    val abandonedAt: Long? = null,
    val found: BookDetails? = null,
    val sharing: LibrarySyncState? = null,
) {
    val shown: Document = document.shownWith(found)

    /** What a search looks in: the shown details and the book's own, so a book is found by either. */
    val searchText: String by lazy {
        listOf(shown, document).distinct()
            .flatMap { listOfNotNull(it.title, it.author, it.seriesName) }
            .joinToString(" ", transform = ::searchWords)
    }
}

/** A query or a visibility toggle filters the current order without sorting the whole library. */
internal fun shelfFlow(
    rows: Flow<List<LibraryRow>?>, preferences: StateFlow<LibraryPreferences>, query: StateFlow<String>,
    sort: (List<LibraryRow>, LibrarySort) -> List<LibraryRow> = ::sortLibrary,
): Flow<LibraryShelf?> {
    val ordered = combine(rows, preferences.map { it.sort }.distinctUntilChanged()) { list, order ->
        list?.let { sort(it, order) }
    }
    // Consuming the full preferences again would emit the old order on a sort change.
    val visibility = preferences.map { it.showAbandoned to it.showFinished }.distinctUntilChanged()
    return combine(ordered, visibility, query) { sorted, (showAbandoned, showFinished), q ->
        if (sorted == null) return@combine null
        if (q.isBlank()) {
            // pr-δ: hide abandoned by default; the filter toggle reveals them.
            // Finished books are hidden only on request (issue #141).
            val visible = sorted.filter { row ->
                (showAbandoned || row.abandonedAt == null) &&
                    (showFinished || row.finishedAt == null)
            }
            LibraryShelf(books = visible, hiddenCount = sorted.size - visible.size)
        } else {
            // pr-δ: search bypasses the filters — a user explicitly
            // searching for a title should always be able to find it.
            val words = searchWords(q).split(' ')
            LibraryShelf(
                books = sorted.filter { row -> words.all { it in row.searchText } },
                hiddenCount = 0,
            )
        }
    }
}

internal fun sortLibrary(list: List<LibraryRow>, by: LibrarySort): List<LibraryRow> = when (by) {
    LibrarySort.RECENTLY_READ -> list.alphabetical({ it.shown.title }).sortedByDescending { it.progressUpdatedAt }
    LibrarySort.RECENTLY_ADDED -> list.sortedByDescending { it.document.id }
    LibrarySort.TITLE -> list.alphabetical({ it.shown.title })
    LibrarySort.AUTHOR -> list.alphabetical({ it.shown.author }, { it.shown.title })
}
