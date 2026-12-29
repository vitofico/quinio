package io.theficos.ereader.data.sync

import io.theficos.ereader.core.model.parseServerTime
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.db.ProgressDao
import io.theficos.ereader.data.local.db.ProgressEntity
import io.theficos.ereader.data.local.db.SyncStateDao
import io.theficos.ereader.data.local.db.SyncStateEntity
import io.theficos.ereader.data.local.db.progressSyncKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SyncOrchestrator(
    private val client: SyncClient,
    private val progressDao: ProgressDao,
    private val documentRepo: DocumentRepository,
    private val syncState: SyncStateDao,
    private val highlights: HighlightSyncer? = null,
    private val sessionProvider: () -> HighlightSyncSession?,
) {

    private val runMutex = Mutex()

    suspend fun runOnce(): SyncResult<Unit> = runMutex.withLock {
        val session = sessionProvider() ?: return@withLock SyncResult.Unauthorized
        val key = progressSyncKey(session.scope)
        val progress = runProgress(session, key)
        if (progress is SyncResult.Unauthorized) return@withLock progress
        val error = progress as? SyncResult.HttpFailure
        if (progress is SyncResult.Success) syncState.clear("$key:error")
        else syncState.set(SyncStateEntity("$key:error", error?.code?.toLong() ?: 0L))
        // A single bad edition or an oversized locator must not hold up the notebook.
        if (progress !is SyncResult.Success && error?.code !in listOf(409, 413)) return@withLock progress
        val notebook = highlights?.runOnce()
        if (notebook != null && notebook !is SyncResult.Success) notebook else progress
    }

    private data class Pending(val row: ProgressEntity, val item: ProgressItemDto)

    private suspend fun runProgress(session: HighlightSyncSession, key: String): SyncResult<Unit> {
        fun isCurrent() = sessionProvider()?.let {
            it.scope == session.scope && it.authorization == session.authorization && it.baseUrl == session.baseUrl
        } == true
        val scope = session.scope
        val cursorKey = "$key:cursor"
        val blocked = progressDao.conflictedHashes(scope).toMutableSet()
        var isolated: SyncResult.HttpFailure? = null
        val dirty = progressDao.dirty(scope)
        val pending = ArrayDeque<List<Pending>>()
        var batch = mutableListOf<Pending>()
        var bytes = 0
        for (row in dirty) {
            val doc = documentRepo.findById(row.documentId) ?: continue // removed during the scan
            val hash = requireNotNull(doc.identity.contentHash)
            if (hash in blocked) continue
            val item = ProgressItemDto(
                document = DocumentIdDto(doc.identity.metadataId, hash, doc.identityHashVersion),
                locator = row.locator,
                percent = row.percent,
                clientUpdatedAt = Instant.ofEpochMilli(row.updatedAt).toString(),
                finishedAt = row.finishedAt?.let { Instant.ofEpochMilli(it).toString() },
                abandonedAt = row.abandonedAt?.let { Instant.ofEpochMilli(it).toString() },
            )
            val size = Json.encodeToString(ProgressItemDto.serializer(), item).toByteArray().size + 1
            if (batch.isNotEmpty() && (bytes + size > 512_000 || batch.size >= 250)) {
                pending.addLast(batch)
                batch = mutableListOf()
                bytes = 0
            }
            batch.add(Pending(row, item))
            bytes += size
        }
        if (batch.isNotEmpty()) pending.addLast(batch)
        while (pending.isNotEmpty()) {
            blocked.addAll(progressDao.conflictedHashes(scope))
            val sending = pending.removeFirst().filterNot { it.item.document.contentHash in blocked }
            if (sending.isEmpty()) continue
            if (!isCurrent()) return SyncResult.Unauthorized
            val response = client.pushProgress(session, ProgressPushBody(sending.map { it.item }))
            if (!isCurrent()) return SyncResult.Unauthorized
            when (response) {
                is SyncResult.Success -> {
                    val results = response.value.results
                    if (results.size != sending.size || results.zip(sending).any { (ack, sent) ->
                        ack.document.contentHash != sent.item.document.contentHash || ack.status !in listOf("accepted", "stale")
                    }) return SyncResult.HttpFailure(0, "Invalid progress acknowledgement")
                    if (results.any { it.status == "stale" }) {
                        // Persist repair before acknowledging. A later batch or pull may fail.
                        syncState.clear(cursorKey)
                        syncState.clear("$key:documents")
                    }
                    sending.forEach { progressDao.markSyncedIfUnchanged(it.row) }
                }
                is SyncResult.HttpFailure -> when (response.code) {
                    413 -> if (sending.size > 1) {
                        val middle = sending.size / 2
                        pending.addFirst(sending.drop(middle))
                        pending.addFirst(sending.take(middle))
                    } else isolated = response
                    409 -> {
                        val hash = conflictHash(response.body)
                        if (hash == null || sending.none { it.item.document.contentHash == hash }) return response
                        blocked.add(hash)
                        isolated = response
                        pending.addFirst(sending)
                    }
                    else -> return response
                }
                else -> return response.asUnit()
            }
        }

        // A prior snapshot may have skipped books that were not yet downloaded.
        val documents = progressDao.latestDocumentId()
        val unchanged = syncState.lastPulled("$key:documents") == documents
        val cursor = if (unchanged) syncState.lastPulled(cursorKey)?.let { "v1:$it" } else null
        val since = if (unchanged) syncState.lastPulled(key) ?: 0L else 0L
        if (!isCurrent()) return SyncResult.Unauthorized
        var pulled = client.pullProgress(session, Instant.ofEpochMilli(since).toString(), cursor ?: "start")
        if (cursor != null && pulled is SyncResult.HttpFailure && pulled.code == 409 &&
            pulled.body.contains("progress_cursor_reset_required")) {
            if (!isCurrent()) return SyncResult.Unauthorized
            pulled = client.pullProgress(session, Instant.EPOCH.toString(), "start")
        }
        if (pulled !is SyncResult.Success) return pulled.asUnit()
        if (!isCurrent()) return SyncResult.Unauthorized
        val page = pulled.value
        val next = page.nextCursor?.let {
            if (!it.startsWith("v1:")) return SyncResult.HttpFailure(0, "Invalid progress cursor")
            it.substring(3).toLongOrNull()?.takeIf { n -> n >= 0 }
                ?: return SyncResult.HttpFailure(0, "Invalid progress cursor")
        }
        progressDao.expireHistory(System.currentTimeMillis())
        applyProgressItems(page.items, scope)
        syncState.recordProgress(key, parseServerTime(page.serverTime).toEpochMilli(), next, documents)
        return isolated ?: SyncResult.Success(Unit)
    }

    private fun conflictHash(body: String): String? = runCatching {
        val detail = Json.parseToJsonElement(body).jsonObject["detail"]?.jsonObject
        if (detail?.get("error")?.jsonPrimitive?.content == "metadata_id_conflict")
            detail?.get("incoming_identity_hash")?.jsonPrimitive?.content else null
    }.getOrNull()

    /**
     * Apply a caller-supplied batch of pulled progress items to local storage.
     * Pure local effect: no network, no watermark write. Each item attaches to
     * its local document via [DocumentRepository.findEdition]; items with no
     * matching document are silently skipped (same as the pull path). The
     * restore flow calls this directly with items it already pulled, so reading
     * positions are restored without depending on the sync cursor.
     */
    suspend fun applyProgressItems(items: List<ProgressItemDto>, scope: String? = sessionProvider()?.scope) {
        val owner = scope ?: return
        progressDao.applyPulled(items.mapNotNull { pulledRow(it, owner) })
    }

    suspend fun moveOwnership(previousScopes: List<String>, targetScope: String) = runMutex.withLock {
        progressDao.transferOwnership(previousScopes, targetScope)
    }

    private suspend fun pulledRow(item: ProgressItemDto, scope: String): ProgressEntity? {
        val doc = documentRepo.findEdition(item.document.contentHash, item.document.identityHashVersion) ?: return null
        val incomingUpdatedAt = parseServerTime(item.clientUpdatedAt).toEpochMilli()
        val incomingFinishedAt = item.finishedAt?.let { parseServerTime(it).toEpochMilli() }
        val incomingAbandonedAt = item.abandonedAt?.let { parseServerTime(it).toEpochMilli() }
        // Terminal-state invariant (coordinator §3.10): if the server emits
        // both flags on a legacy row (server's defensive read should already
        // have dropped abandoned_at, but we double-defend here), finished
        // wins. `percent` is whatever the server emitted.
        val effectiveAbandonedAt =
            if (incomingFinishedAt != null) null else incomingAbandonedAt
        return ProgressEntity(
            documentId = doc.id,
            ownerScope = scope,
            locator = item.locator,
            percent = item.percent,
            updatedAt = incomingUpdatedAt,
            localUpdatedAt = incomingUpdatedAt,
            syncedAt = incomingUpdatedAt,
            finishedAt = incomingFinishedAt,
            abandonedAt = effectiveAbandonedAt,
        )
    }

    private fun <T> SyncResult<T>.asUnit(): SyncResult<Unit> = when (this) {
        is SyncResult.Success -> SyncResult.Success(Unit)
        is SyncResult.Unauthorized -> this
        is SyncResult.HttpFailure -> this
        is SyncResult.NetworkFailure -> this
    }

}
