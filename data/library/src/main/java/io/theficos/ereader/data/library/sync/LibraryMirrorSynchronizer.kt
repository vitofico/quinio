package io.theficos.ereader.data.library.sync

import io.theficos.ereader.data.library.LibraryClient
import io.theficos.ereader.data.library.LibraryHttpException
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val sessionProvider: () -> LibraryMirrorSession?,
) {
    private val mutex = Mutex()
    private val json = Json { encodeDefaults = true }

    suspend fun runOnce(): UploadResult = mutex.withLock {
        val session = sessionProvider() ?: return@withLock UploadResult(0, 0, false)
        fun checkOwner() {
            if (!session.isCurrent()) throw CancellationException("Library account changed")
        }
        checkOwner()
        // Scan before publishing. Retain tombstones by hash even when the device file is deleted.
        var complete = false
        for (page in 0 until 1000) {
            val response = session.client.listItems("1970-01-01T00:00:00Z", 200, page * 200)
            checkOwner()
            for (row in response.items.filter { it.deletedAt != null }) {
                states.markRemoved(session.scope, row.contentHash)
            }
            if (response.items.size < 200) {
                complete = true
                break
            }
        }
        if (!complete) throw IOException("Library snapshot exceeds page limit")
        val local = documents.observeAll().first().sortedBy { it.contentHash }
        val now = Instant.now().toString()
        val submittedStates = mutableMapOf<String, LibrarySyncState?>()
        val queued = local.mapNotNull { doc ->
            val state = states.find(session.scope, doc.contentHash)
            if (state?.removed == true && !state.readdPending) return@mapNotNull null
            submittedStates[doc.contentHash] = state
            val entry = doc.toEntry(now, session.sendCatalogIds, state?.readdPending == true)
            val fingerprint = fingerprint(entry)
            if (state?.conflictFingerprint == fingerprint) null else entry
        }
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
        for (chunk in queued.chunked(500)) sendBatch(chunk)
        UploadResult(queued.size, succeeded, false)
    }

    private fun fingerprint(entry: LibrarySyncEntry): String {
        val payload = json.encodeToString(LibrarySyncEntry.serializer(), entry.copy(lastSeenAt = null, allowReactivate = null))
        return MessageDigest.getInstance("SHA-256").digest(payload.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun DocumentEntity.toEntry(now: String, catalogIds: Boolean, readd: Boolean) = LibrarySyncEntry(
        identityHash = contentHash, identityHashVersion = identityHashVersion, lastSeenAt = now,
        metadataId = metadataId, title = title, authors = parseAuthors(author), seriesName = seriesName,
        seriesIndex = seriesIndex, opdsHref = downloadUrl, catalogId = catalogId?.takeIf { catalogIds },
        allowReactivate = readd,
    )
}
