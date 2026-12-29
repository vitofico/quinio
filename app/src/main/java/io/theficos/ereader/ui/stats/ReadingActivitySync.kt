package io.theficos.ereader.ui.stats

import android.content.SharedPreferences
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.data.library.LibraryClient
import io.theficos.ereader.data.library.ReadingActivity
import io.theficos.ereader.data.library.ReadingActivityUpload
import io.theficos.ereader.data.local.db.ReadingSessionEntity
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class StatsClearTarget(val owner: String?, val synced: Boolean)

data class ReadingActivityState(
    val owner: String? = null,
    val enabled: Boolean = false,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val cutoff: Long = 0,
    val remote: List<ReadingActivity> = emptyList(),
)

/** Exchanges the device's own rows; downloaded sessions never enter the local recorder. */
class ReadingActivitySync(
    private val repository: ReadingStatsRepository,
    private val preferences: SharedPreferences,
    private val account: StateFlow<AccountCredentials?>,
    private val ownerOf: (AccountCredentials) -> String?,
    private val clientFor: (AccountCredentials) -> LibraryClient,
    scope: CoroutineScope,
) {
    private val device = preferences.getString("device", null) ?: UUID.randomUUID().toString().also {
        preferences.edit().putString("device", it).apply()
    }
    private val mutex = Mutex()
    private val refreshes = MutableStateFlow(0)
    /** The last complete download and its owner, for the server to confirm instead of repeating. */
    private var history: Pair<String, Snapshot>? = null
    private val currentOwner: String? get() = account.value?.let(ownerOf)
    private fun initialState(owner: String?): ReadingActivityState {
        val consent = owner != null && enabled(owner)
        return ReadingActivityState(owner, enabled = consent, busy = consent)
    }

    private val _state = MutableStateFlow(initialState(currentOwner))
    val state = _state.asStateFlow()

    // A login change, an in-flight consent change or an initial pull suspends destructive actions.
    internal val clearTarget = combine(account, state, repository.sessionOwner) { _, _, _ -> currentClearTarget() }

    private fun currentClearTarget(): StatsClearTarget? {
        val owner = currentOwner
        val snapshot = state.value
        val consent = owner != null && enabled(owner)
        if (snapshot.busy || snapshot.owner != owner || repository.sessionOwner.value != owner ||
            snapshot.enabled != consent) return null
        return StatsClearTarget(owner, consent)
    }

    init {
        scope.launch {
            combine(account, repository.sessions, refreshes) { credentials, _, _ -> credentials }
                .conflate()
                .collect { credentials ->
                    mutex.withLock {
                        if (account.value != credentials) return@withLock
                        val owner = credentials?.let(ownerOf)
                        var visible = state.value.takeIf { it.owner == owner } ?: initialState(owner)
                        if (visible.busy) _state.value = visible
                        if (credentials == null || owner == null || !enabled(owner)) {
                            _state.value = ReadingActivityState(owner = owner, failed = visible.failed)
                            return@withLock
                        }
                        try {
                            val client = clientFor(credentials)
                            val snapshot = pull(client, history?.takeIf { it.first == owner }?.second)
                            if (account.value != credentials) return@withLock
                            history = owner to snapshot
                            val (cutoff, remote, removed) = snapshot
                            val owned = repository.syncableHistory(owner)
                            val removedHere = owned.filter { uploadId(it) in removed }.map { it.id }
                            if (removedHere.isNotEmpty()) repository.removeSyncedSessions(owner, removedHere)
                            if (owned.any { it.startedAt <= cutoff }) repository.clearSyncedHistory(owner, cutoff)
                            visible = ReadingActivityState(owner, enabled = true, cutoff = cutoff, remote = remote.values.toList())
                            val pending = owned.filter { it.startedAt > cutoff && uploadId(it) !in removed }
                                .map { activity(it) }.filter { it.id !in remote }
                            for (batch in pending.chunked(100)) {
                                client.uploadReadingActivity(ReadingActivityUpload(cutoff, batch))
                            }
                            if (account.value == credentials) _state.value = visible
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            if (account.value == credentials) _state.value = visible.copy(enabled = true, busy = false, failed = true)
                        }
                    }
                }
        }
    }

    fun refresh() { refreshes.update { it + 1 } }

    suspend fun setEnabled(enable: Boolean) = change { client, owner ->
        history = null
        if (enable) {
            client.listReadingActivity(null)
            check(currentOwner == owner)
            // Only sessions belonging to this account are eligible, including existing history.
        }
        preferences.edit().putBoolean(consentKey(owner), enable).apply()
        _state.value = ReadingActivityState(owner, enabled = enable)
        refresh()
    }

    /** Serialize with consent changes. A stale local confirmation must never issue a remote delete. */
    internal suspend fun clear(target: StatsClearTarget): Boolean = mutex.withLock {
        if (currentClearTarget() != target) return@withLock false
        if (!target.synced) {
            return@withLock repository.clearLocal(target.owner) { currentClearTarget() == target }
        }
        val credentials = account.value ?: return@withLock false
        val owner = target.owner ?: return@withLock false
        if (ownerOf(credentials) != owner) return@withLock false
        history = null
        val cutoff = clientFor(credentials).clearReadingActivity().clearedBefore
        repository.clearSyncedHistory(owner, cutoff)
        if (currentOwner == owner) _state.value = ReadingActivityState(owner, enabled = true, cutoff = cutoff)
        refresh()
        true
    }

    fun merged(local: List<ReadingSessionEntity>, snapshot: ReadingActivityState): List<ReadingSessionEntity> {
        if (snapshot.owner != currentOwner || !snapshot.enabled) return local
        val seen = local.asSequence().filter { it.owner == snapshot.owner }.map { uploadId(it) }.toSet()
        return local.filter { it.owner != snapshot.owner || it.startedAt > snapshot.cutoff } +
            snapshot.remote.filter { it.id !in seen }.map { it.toSession(snapshot.owner) }
    }

    private suspend fun change(action: suspend (LibraryClient, String) -> Unit) {
        val credentials = account.value ?: return
        val owner = ownerOf(credentials) ?: return
        mutex.withLock {
            if (account.value != credentials) return@withLock
            val before = state.value.takeIf { it.owner == owner } ?: ReadingActivityState(owner = owner)
            _state.value = before.copy(busy = true, failed = false)
            try {
                action(clientFor(credentials), owner)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (account.value == credentials) _state.value = before.copy(failed = true)
            } finally {
                if (account.value == credentials) _state.update { it.copy(busy = false) }
            }
        }
    }

    private fun enabled(owner: String) = preferences.getBoolean(consentKey(owner), false)
    private fun consentKey(owner: String) = "consent:$owner"

    private fun uploadId(row: ReadingSessionEntity): String =
        UUID.nameUUIDFromBytes("$device:${row.id}:${row.startedAt}:${row.bookKey}".toByteArray(Charsets.UTF_8)).toString()

    private fun activity(row: ReadingSessionEntity) = ReadingActivity(
        id = uploadId(row),
        bookKey = row.bookKey,
        title = row.title.take(512),
        startedAt = row.startedAt,
        utcOffsetSeconds = row.utcOffsetSeconds,
        activeSeconds = row.activeSeconds,
        words = row.wordsRead,
    )

    private data class Snapshot(val cutoff: Long, val rows: Map<String, ReadingActivity>, val removed: Set<String>, val revision: Long?)

    private suspend fun pull(client: LibraryClient, previous: Snapshot?): Snapshot {
        var cursor: String? = null
        var cutoff = 0L
        var revision: Long? = null
        val rows = mutableMapOf<String, ReadingActivity>()
        val removed = mutableSetOf<String>()
        val cursors = mutableSetOf<String>()
        for (pageNumber in 0 until 1000) {
            val page = client.listReadingActivity(cursor, previous?.revision.takeIf { pageNumber == 0 })
            if (page.unchanged) {
                check(pageNumber == 0 && previous?.revision != null && page.revision == previous.revision &&
                    page.clearedBefore == previous.cutoff) { "Missing activity snapshot" }
                return previous
            }
            if (pageNumber == 0) {
                revision = page.revision
                removed += page.removed
            } else {
                check(cutoff == page.clearedBefore && revision == page.revision) { "Activity changed while paging" }
                check(page.removed.isEmpty()) { "Unexpected activity removals page" }
            }
            cutoff = page.clearedBefore
            page.sessions.filter { it.id !in removed }.forEach { rows[it.id] = it }
            cursor = page.next ?: return Snapshot(cutoff, rows, removed, revision)
            check(cursors.add(cursor)) { "Activity cursor did not advance" }
        }
        error("Activity snapshot exceeds page limit")
    }
}

private fun ReadingActivity.toSession(owner: String?) = ReadingSessionEntity(
    bookKey = bookKey,
    title = title,
    author = null,
    startedAt = startedAt,
    endedAt = startedAt + activeSeconds * 1_000,
    utcOffsetSeconds = utcOffsetSeconds,
    activeSeconds = activeSeconds,
    progressionRead = 0.0,
    wordsRead = words,
    owner = owner,
)
