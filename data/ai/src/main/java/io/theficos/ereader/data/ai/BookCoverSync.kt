package io.theficos.ereader.data.ai

import android.content.SharedPreferences
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class CoverSelection(
    @SerialName("content_hash") val book: String,
    @SerialName("cover_url") val url: String?,
    @SerialName("follow_painting") val followPainting: Boolean = false,
    @SerialName("changed_at") val changedAt: Long,
    @SerialName("mutation_id") val mutationId: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val painted: Boolean = false,
)

@Serializable
internal data class CoverSelectionPage(val items: List<CoverSelection>, val next: String? = null)

@Serializable
internal data class CoverSelectionUpload(val items: List<CoverSelection>)

/** Keeps explicit edits across restarts and scopes both pending edits and the shelf cache to the account. */
class BookCoverSync(
    private val preferences: SharedPreferences,
    initiallyVisible: Boolean = true,
    private val connected: () -> Boolean = { true },
) {
    @Volatile private var visible = initiallyVisible

    fun setVisible(show: Boolean) {
        if (visible == show) return
        visible = show
        refresh()
    }

    @Serializable
    private data class Cache(
        val remote: Map<String, CoverSelection> = emptyMap(),
        val pending: Map<String, CoverSelection> = emptyMap(),
    )

    internal data class Selections(val owner: String, val items: Map<String, CoverSelection>, val refresh: Long)

    private val lock = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val state = MutableStateFlow<Selections?>(null)
    private var unsupportedOwner: String? = null
    internal val selections = state.asStateFlow()

    internal suspend fun select(owner: String, book: String, url: String?, followPainting: Boolean = false) {
        lock.withLock {
            val current = read(owner)
            val latest = maxOf(current.remote[book]?.changedAt ?: 0, current.pending[book]?.changedAt ?: 0)
            val edit = CoverSelection(book, url, followPainting, maxOf(System.currentTimeMillis(), latest + 1), UUID.randomUUID().toString())
            val next = current.copy(pending = current.pending + (book to edit))
            save(owner, next)
            if (state.value?.owner == owner) publish(owner, next)
        }
        refresh()
    }

    fun refresh() { wake.trySend(Unit) }

    /** The caller supplies an HTTP client bound to this account and cancels this loop when it changes. */
    suspend fun follow(owner: String, client: AiClient) {
        lock.withLock {
            unsupportedOwner = null
            publish(owner, read(owner))
        }
        while (true) {
            // Foreground pulls stop as soon as the last artwork screen is gone. Pending edits
            // still retry without that screen. A network callback wakes the loop on reconnect.
            if (!connected() || (!visible && lock.withLock { read(owner).pending.isEmpty() })) {
                wake.receive()
                continue
            }
            try {
                sync(owner, client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiHttpException) {
                if (e.code == 404) lock.withLock {
                    unsupportedOwner = owner
                    publish(owner, read(owner))
                } else Log.d("BookCoverSync", "Cover sync will retry after HTTP ${e.code}")
            } catch (e: Exception) {
                Log.d("BookCoverSync", "Cover sync will retry", e)
            }
            withTimeoutOrNull(if (unsupportedOwner == owner) 300_000L else 60_000L) { wake.receive() }
        }
    }

    private suspend fun sync(owner: String, client: AiClient) {
        val pending = lock.withLock { read(owner).pending }
        for (edit in pending.values) client.setCoverSelection(edit)
        val remote = buildMap {
            var after: String? = null
            do {
                val page = client.getCoverSelections(after)
                for (item in page.items) put(item.book, item)
                check(page.next == null || page.next != after) { "Cover selection cursor did not advance" }
                after = page.next
            } while (after != null)
        }
        lock.withLock {
            val current = read(owner)
            val next = Cache(remote, current.pending.filter { (book, edit) ->
                edit.mutationId != pending[book]?.mutationId
            })
            if (current != next) save(owner, next)
            unsupportedOwner = null
            publish(owner, next)
        }
    }

    private fun publish(owner: String, cache: Cache) {
        val items = if (unsupportedOwner == owner) cache.remote else cache.remote + cache.pending
        state.value = Selections(owner, items, (state.value?.refresh ?: 0) + 1)
    }

    private fun read(owner: String): Cache =
        preferences.getString(owner, null)?.let { json.decodeFromString<Cache>(it) } ?: Cache()

    private fun save(owner: String, cache: Cache) {
        check(preferences.edit().putString(owner, json.encodeToString(Cache.serializer(), cache)).commit()) {
            "Couldn't save the book's cover selection"
        }
    }
}
