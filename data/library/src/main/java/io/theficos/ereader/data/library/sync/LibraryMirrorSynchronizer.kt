package io.theficos.ereader.data.library.sync

import android.content.SharedPreferences
import io.theficos.ereader.data.library.LibraryClient
import io.theficos.ereader.data.library.LibraryHttpException
import io.theficos.ereader.data.library.LibraryItemResponse
import io.theficos.ereader.data.library.LibrarySyncEntry
import io.theficos.ereader.data.library.LibrarySyncRequest
import io.theficos.ereader.data.library.UploadResult
import io.theficos.ereader.data.library.parseAuthors
import io.theficos.ereader.data.local.db.DocumentDao
import io.theficos.ereader.data.local.db.DocumentEntity
import io.theficos.ereader.data.local.db.LibrarySyncState
import io.theficos.ereader.data.local.db.LibrarySyncStateDao
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The client must be bound to this exact login, never a mutable credential provider. */
class LibraryMirrorSession(
    val scope: String,
    val client: LibraryClient,
    val isCurrent: () -> Boolean,
    val sendCatalogIds: Boolean,
)

/** One policy shared by startup, imports and WorkManager. A heartbeat never re-adds a removed book. */
class LibraryMirrorSynchronizer(
    private val documents: DocumentDao,
    private val states: LibrarySyncStateDao,
    /** Per account: the server revision and the local entries that last agreed. Never backed up. */
    private val settled: SharedPreferences,
    private val sessionProvider: () -> LibraryMirrorSession?,
) {
    private class Flight(val session: LibraryMirrorSession) {
        val result = CompletableDeferred<UploadResult>()
        var checkChanges = false
    }

    private val flights = mutableMapOf<String, Flight>()
    private val json = Json { encodeDefaults = true }

    /** Startup and durable work share a pass. A concurrent import needs a new scan
     * only if its document or a pending re-add was absent from our local snapshot. */
    suspend fun runOnce(): UploadResult {
        val session = sessionProvider() ?: return UploadResult(0, 0, false)
        val mine = Flight(session)
        val running = synchronized(flights) {
            val current = flights[session.scope]
            if (current != null && current.session.isCurrent()) {
                current.checkChanges = true
                current
            } else {
                flights[session.scope] = mine
                mine
            }
        }
        if (running !== mine) return running.result.await()
        try {
            var pass = reconcile(session)
            while (true) {
                val check = synchronized(flights) {
                    if (mine.checkChanges) {
                        mine.checkChanges = false
                        true
                    } else {
                        flights.remove(session.scope, mine)
                        false
                    }
                }
                if (!check) break
                val local = documents.observeAll().first().sortedBy { it.contentHash }
                if (local != pass.first || states.forOwner(session.scope).any { it.readdPending }) {
                    pass = reconcile(session)
                }
            }
            mine.result.complete(pass.second)
            return pass.second
        } catch (failure: Throwable) {
            synchronized(flights) { flights.remove(session.scope, mine) }
            mine.result.completeExceptionally(failure)
            throw failure
        }
    }

    private suspend fun reconcile(session: LibraryMirrorSession): Pair<List<DocumentEntity>, UploadResult> {
        fun checkOwner() {
            if (!session.isCurrent()) throw CancellationException("Library account changed")
        }
        checkOwner()
        val agreed = settled.getString(session.scope, null)?.split(' ')?.takeIf { it.size == 2 }
        val before = plan(session)
        // Any local difference, or a deliberate re-add, needs the complete pass below.
        val known = agreed?.first()?.takeIf { !before.readds && agreed.last() == before.digest }
        // Scan before publishing. Retain tombstones by hash even when the device file is deleted.
        var complete = false
        var revision: String? = null
        val shelf = mutableMapOf<String, LibraryItemResponse>()
        for (page in 0 until 1000) {
            val response = session.client.listItems("1970-01-01T00:00:00Z", 200, page * 200,
                knownRevision = known.takeIf { page == 0 } ?: "start")
            checkOwner()
            if (response.unchanged) {
                if (page != 0 || known == null || response.revision != known) throw IOException("Invalid library revision")
                return before.local to UploadResult(0, 0, false)
            }
            // A shelf that changed while paging cannot vouch for a later short answer.
            revision = response.revision.takeIf { page == 0 || it == revision }
            val active = response.items.filter { it.deletedAt == null }.map { it.contentHash }
            response.items.associateByTo(shelf) { it.contentHash }
            if (active.isNotEmpty()) states.markActive(session.scope, active)
            for (row in response.items.filter { it.deletedAt != null }) {
                states.markRemoved(session.scope, row.contentHash)
            }
            if (response.items.size < 200) {
                complete = true
                break
            }
        }
        if (!complete) throw IOException("Library snapshot exceeds page limit")
        val plan = plan(session)
        val (local, queued, submittedStates) = plan
        val (unchanged, changed) = queued.partition { it.allowReactivate != true && shelf[it.identityHash]?.holds(it) == true }
        for (entry in unchanged) states.acknowledge(session.scope, entry.identityHash, submittedStates[entry.identityHash])
        var succeeded = 0
        var guardSupported = true
        suspend fun sendBatch(batch: List<LibrarySyncEntry>) {
            var remaining = batch
            while (remaining.isNotEmpty()) {
                checkOwner()
                try {
                    session.client.syncBatch(LibrarySyncRequest(if (guardSupported) remaining else
                        remaining.map { it.copy(allowReactivate = null) }))
                    checkOwner()
                    for (entry in remaining) states.acknowledge(session.scope, entry.identityHash, submittedStates[entry.identityHash])
                    succeeded += remaining.size
                    return
                } catch (error: LibraryHttpException) {
                    // Older servers reject this additive field. The preflight tombstones still
                    // protect their ordinary offline reconnect path; new servers also close races.
                    if (guardSupported && error.code == 422 && error.body.contains("allow_reactivate") &&
                        error.body.contains("extra_forbidden")) {
                        guardSupported = false
                        continue
                    }
                    if (error.code == 413 && remaining.size > 1) {
                        val middle = remaining.size / 2
                        sendBatch(remaining.take(middle))
                        sendBatch(remaining.drop(middle))
                        return
                    }
                    val conflictHash = if (error.code == 409) runCatching {
                        val detail = Json.parseToJsonElement(error.body).jsonObject["detail"]!!.jsonObject
                        if (detail["error"]?.jsonPrimitive?.content == "metadata_id_conflict")
                            detail["incoming_identity_hash"]?.jsonPrimitive?.content else null
                    }.getOrNull() else null
                    val rejected = remaining.firstOrNull { it.identityHash == conflictHash } ?: throw error
                    checkOwner()
                    states.recordConflict(session.scope, rejected.identityHash, fingerprint(rejected), submittedStates[rejected.identityHash])
                    // Every retry removes one rejected identity, so unchanged inputs cannot loop.
                    remaining = remaining.filter { it.identityHash != rejected.identityHash }
                }
            }
        }
        for (chunk in changed.chunked(500)) sendBatch(chunk)
        checkOwner()
        settled.edit().apply {
            if (revision == null) remove(session.scope) else putString(session.scope, "$revision ${plan.digest}")
        }.apply()
        return local to UploadResult(changed.size, succeeded, false)
    }

    private data class Plan(
        val local: List<DocumentEntity>,
        val queued: List<LibrarySyncEntry>,
        val submittedStates: Map<String, LibrarySyncState?>,
        val digest: String,
        val readds: Boolean,
    )

    /** What this device would publish now, and a digest that changes with any of it. */
    private suspend fun plan(session: LibraryMirrorSession): Plan {
        val local = documents.observeAll().first().sortedBy { it.contentHash }
        val now = Instant.now().toString()
        val known = states.forOwner(session.scope).associateBy { it.contentHash }
        val submittedStates = mutableMapOf<String, LibrarySyncState?>()
        val fingerprints = StringBuilder()
        val queued = local.mapNotNull { doc ->
            val state = known[doc.contentHash]
            if (state?.removed == true && !state.readdPending) return@mapNotNull null
            submittedStates[doc.contentHash] = state
            val entry = doc.toEntry(now, session.sendCatalogIds, state?.readdPending == true)
            val fingerprint = fingerprint(entry)
            if (state?.conflictFingerprint == fingerprint) return@mapNotNull null
            fingerprints.append(fingerprint)
            entry
        }
        return Plan(local, queued, submittedStates, sha256(fingerprints.toString()), known.values.any { it.readdPending })
    }

    /** Whether the server would skip [entry]: the comparison of `POST /library/v1/sync`. */
    private fun LibraryItemResponse.holds(entry: LibrarySyncEntry) = deletedAt == null &&
        identityHashVersion >= entry.identityHashVersion && title == entry.title.orEmpty() && authors == entry.authors &&
        metadataId == entry.metadataId && seriesName == entry.seriesName && seriesIndex == entry.seriesIndex &&
        isbn == entry.isbn && language == entry.language && subjects == entry.subjects && opdsHref == entry.opdsHref &&
        (entry.catalogId == null || catalogId == entry.catalogId)

    private fun fingerprint(entry: LibrarySyncEntry): String {
        val payload = json.encodeToString(LibrarySyncEntry.serializer(), entry.copy(lastSeenAt = null, allowReactivate = null))
        return sha256(payload)
    }

    private fun sha256(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun DocumentEntity.toEntry(now: String, catalogIds: Boolean, readd: Boolean) = LibrarySyncEntry(
        identityHash = contentHash, identityHashVersion = identityHashVersion, lastSeenAt = now,
        metadataId = metadataId, title = title, authors = parseAuthors(author), seriesName = seriesName,
        seriesIndex = seriesIndex, opdsHref = downloadUrl, catalogId = catalogId?.takeIf { catalogIds },
        allowReactivate = readd,
    )
}
