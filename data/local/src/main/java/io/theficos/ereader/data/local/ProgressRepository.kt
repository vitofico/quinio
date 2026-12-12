package io.theficos.ereader.data.local

import io.theficos.ereader.core.model.Progress
import io.theficos.ereader.data.local.db.ProgressDao
import io.theficos.ereader.data.local.db.ProgressEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.ExperimentalCoroutinesApi

class ProgressRepository(
    private val dao: ProgressDao,
    private val scopeProvider: () -> String = { "" },
    private val scopeFlow: Flow<String> = flowOf(""),
) {
    /** A reader lifetime keeps saving to its original owner even if the login changes. */
    fun forCurrentOwner(): ProgressRepository {
        val owner = scopeProvider()
        return ProgressRepository(dao, { owner }, flowOf(owner))
    }

    fun currentScope(): String = scopeProvider()

    suspend fun importGuestProgress() = dao.importGuest(scopeProvider())

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeAll(): Flow<Map<Long, Progress>> = scopeFlow.flatMapLatest { scope ->
        dao.observeVisible(scope).map { rows -> rows.associate { it.documentId to it.toDomain() } }
    }
    suspend fun get(documentId: Long): Progress? =
        dao.findVisible(documentId, scopeProvider())?.toDomain()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(documentId: Long): Flow<Progress?> = scopeFlow.flatMapLatest { scope ->
        dao.observeByDocument(documentId, scope).map { it?.toDomain() }
    }

    private suspend fun writeScope(documentId: Long): String {
        val scope = scopeProvider()
        // Upgraded/guest reading stays on this device until the reader explicitly imports it.
        return if (scope.isNotEmpty() && dao.findByDocument(documentId, scope) == null &&
            dao.findByDocument(documentId, "") != null) "" else scope
    }

    suspend fun save(progress: Progress) {
        val scope = writeScope(progress.documentId)
        val now = System.currentTimeMillis()
        dao.saveLocal(ProgressEntity(
            documentId = progress.documentId,
            ownerScope = scope,
            locator = progress.locator,
            percent = progress.percent,
            updatedAt = progress.updatedAt,
            localUpdatedAt = now,
            syncedAt = 0L,
            finishedAt = progress.finishedAt,
            abandonedAt = progress.abandonedAt,
        ))
    }

    suspend fun superseded(documentId: Long): Progress? {
        dao.expireHistory(System.currentTimeMillis())
        val row = dao.findByDocument(documentId, scopeProvider()) ?: return null
        return Progress(documentId, row.previousLocator ?: return null, row.previousPercent ?: return null, row.updatedAt)
    }

    suspend fun dismissSuperseded(documentId: Long) = dao.dismissHistory(documentId, scopeProvider())

    suspend fun dirty(): List<Progress> = dao.dirty(scopeProvider()).map { it.toDomain() }

    suspend fun markSynced(documentId: Long, syncedAt: Long) =
        dao.markSynced(documentId, syncedAt, scopeProvider())

    /**
     * Mark the document as abandoned. Bumps both `updatedAt` and
     * `localUpdatedAt` to [now] (pr-α: load-bearing — the LWW guard on the
     * server only accepts the row when `client_updated_at` is strictly
     * newer than the stored value). Clears `finishedAt` if set; preserves
     * `percent`.
     */
    suspend fun markAbandoned(documentId: Long, now: Long) =
        dao.markAbandoned(documentId, now, writeScope(documentId))

    /**
     * Inverse of [markAbandoned]: clears `abandonedAt` without touching
     * `percent`. Same LWW timestamp semantics.
     */
    suspend fun unmarkAbandoned(documentId: Long, now: Long) =
        dao.unmarkAbandoned(documentId, now, writeScope(documentId))

    suspend fun resetForDocument(documentId: Long, now: Long): Pair<String, Long> {
        val owner = writeScope(documentId)
        val saved = dao.saveLocal(ProgressEntity(
            documentId = documentId,
            ownerScope = owner,
            locator = "",
            percent = 0.0,
            updatedAt = now,
            localUpdatedAt = now,
            syncedAt = 0L,
            finishedAt = null,
        ))
        return owner to saved.updatedAt
    }

    private fun ProgressEntity.toDomain(): Progress =
        Progress(
            documentId = documentId,
            locator = locator,
            percent = percent,
            updatedAt = updatedAt,
            finishedAt = finishedAt,
            abandonedAt = abandonedAt,
        )
}
