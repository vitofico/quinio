package io.theficos.ereader.taste

import android.content.Context
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.data.library.BookRating
import io.theficos.ereader.data.library.BookRatingSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class RatingSyncStatus { UNAVAILABLE, OFF, SYNCING, SYNCED, FAILED }

@Serializable
private data class Snapshot(
    val rows: Map<String, BookRating> = emptyMap(),
    val pending: Set<String> = emptySet(),
) {
    fun visible() = rows.values.mapNotNull { row -> row.stars?.let { row.bookKey to it } }.toMap()
}

// Same ordering as the service. In particular a tied deletion cannot be resurrected.
private val ratingOrder = compareBy<BookRating>({ it.updatedAt }, { it.stars ?: 6 })

internal class RatingStore(
    context: Context,
    private val account: StateFlow<AccountCredentials?>,
    private val ownerOf: (AccountCredentials) -> String?,
    private val clientFor: (AccountCredentials) -> BookRatingSync,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val deviceOnly: suspend (AccountCredentials) -> Set<String> = { emptySet() },
) {
    private val prefs = context.applicationContext.getSharedPreferences("book_ratings", Context.MODE_PRIVATE)
    private var active = account.value
    private var owner = active?.let(ownerOf)
    private var generation = 0L
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val key get() = owner?.let { "account:$it" } ?: "guest"
    private var snapshot = load()
    private val visible = MutableStateFlow(snapshot.visible())
    private val scoped = MutableStateFlow(owner to visible.value)
    fun forOwner(expected: String?) = scoped.asStateFlow().map { (who, stars) ->
        if (who == expected && account.value?.let(ownerOf) == expected) stars else emptyMap()
    }

    private fun publish() {
        val votes = snapshot.visible()
        scoped.value = owner to votes
        visible.value = votes
    }

    private val prompts = MutableStateFlow(prefs.getBoolean("prompts:$key", true))
    private val enabled = MutableStateFlow(owner != null && prefs.getBoolean("sync:$key", false))
    private val status = MutableStateFlow(initialStatus())

    val ratings: StateFlow<Map<String, Int>> = visible.asStateFlow()
    val promptsEnabled: StateFlow<Boolean> = prompts.asStateFlow()
    val syncEnabled: StateFlow<Boolean> = enabled.asStateFlow()
    val syncStatus: StateFlow<RatingSyncStatus> = status.asStateFlow()

    init {
        refresh()
        scope.launch { account.collect { switchIfChanged() } }
        scope.launch { for (request in requests) synchronize() }
    }

    private fun load(): Snapshot {
        val raw = prefs.getString(key, null) ?: return Snapshot()
        return try {
            Json.decodeFromString<Snapshot>(raw).also { saved ->
                require(saved.rows.all { (key, row) -> key == row.bookKey })
                require(saved.rows.keys.containsAll(saved.pending))
            }
        } catch (_: IllegalArgumentException) {
            // A malformed local copy must not prevent startup or bleed into another account.
            Snapshot()
        }
    }

    private fun save(next: Snapshot) {
        if (next == snapshot) return
        prefs.edit().putString(key, Json.encodeToString(next)).apply()
        snapshot = next
        publish()
    }

    private fun initialStatus() = when {
        owner == null -> RatingSyncStatus.UNAVAILABLE
        !enabled.value -> RatingSyncStatus.OFF
        else -> RatingSyncStatus.SYNCING
    }

    @Synchronized private fun switchIfChanged() {
        val current = account.value
        if (current == active) return
        generation++
        active = current
        owner = current?.let(ownerOf)
        snapshot = load()
        publish()
        prompts.value = prefs.getBoolean("prompts:$key", true)
        enabled.value = owner != null && prefs.getBoolean("sync:$key", false)
        status.value = initialStatus()
        if (enabled.value) requests.trySend(Unit)
    }

    @Synchronized fun rate(key: String, stars: Int?) {
        if (active != account.value || key.isBlank() || key.length > 256 || (stars != null && stars !in 1..5)) return
        val old = snapshot.rows[key]
        if (old?.stars == stars) return
        val row = BookRating(key, stars, maxOf(clock(), (old?.updatedAt ?: -1L) + 1))
        save(Snapshot(snapshot.rows + (key to row), snapshot.pending + key))
        refresh()
    }

    @Synchronized fun setPromptsEnabled(value: Boolean) {
        if (active != account.value) return
        prefs.edit().putBoolean("prompts:$key", value).apply()
        prompts.value = value
    }

    @Synchronized fun setSyncEnabled(value: Boolean) {
        if (active != account.value || owner == null || value == enabled.value) return
        generation++
        prefs.edit().putBoolean("sync:$key", value).apply()
        enabled.value = value
        status.value = initialStatus()
        refresh()
    }

    @Synchronized fun refresh() {
        if (active == account.value && enabled.value) {
            status.value = RatingSyncStatus.SYNCING
            requests.trySend(Unit)
        }
    }

    private suspend fun synchronize() {
        val (credentials, revision, changes) = synchronized(this) {
            if (!enabled.value || active != account.value) return
            Triple(active ?: return, generation, snapshot.pending.map { snapshot.rows.getValue(it) })
        }
        fun current() = generation == revision && credentials == account.value && enabled.value
        try {
            val client = clientFor(credentials)
            // An empty batch pulls changes from other devices even without local edits.
            fun local(key: String, excluded: Set<String>) = key.startsWith("document:") || key in excluded
            var excluded = deviceOnly(credentials)
            val eligible = changes.filterNot { local(it.bookKey, excluded) }
            for (group in eligible.chunked(100).ifEmpty { listOf(emptyList()) }) {
                val batch = group.filterNot { local(it.bookKey, excluded) }
                if (!synchronized(this) { current() }) return
                val remote = client.syncRatings(batch)
                excluded = deviceOnly(credentials)
                synchronized(this) {
                    if (!current()) return
                    val rows = snapshot.rows.toMutableMap()
                    val pending = snapshot.pending.toMutableSet()
                    for (row in remote) {
                        if (local(row.bookKey, excluded)) continue
                        val edited = rows[row.bookKey]
                        if (edited == null || ratingOrder.compare(row, edited) >= 0) {
                            rows[row.bookKey] = row
                            pending.remove(row.bookKey)
                        }
                    }
                    // Ack only versions actually returned. An edit during this call stays pending.
                    save(Snapshot(rows, pending))
                    check(batch.none { !local(it.bookKey, excluded) && it.bookKey in pending && rows[it.bookKey] == it })
                }
            }
            synchronized(this) {
                if (current() && snapshot.pending.all { local(it, excluded) }) status.value = RatingSyncStatus.SYNCED
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            synchronized(this) { if (current()) status.value = RatingSyncStatus.FAILED }
        }
    }
}
