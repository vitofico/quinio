package io.theficos.ereader.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ProgressDao {
    @Query("SELECT COALESCE(MAX(id), 0) FROM documents")
    suspend fun latestDocumentId(): Long

    @Query("SELECT id FROM documents")
    suspend fun documentIds(): List<Long>

    @Query("SELECT contentHash FROM library_sync_state WHERE ownerScope = :scope AND conflictFingerprint IS NOT NULL")
    suspend fun conflictedHashes(scope: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(progress: ProgressEntity)

    @Query("SELECT * FROM progress WHERE documentId = :docId AND ownerScope = :scope LIMIT 1")
    suspend fun findByDocument(docId: Long, scope: String = ""): ProgressEntity?

    @Query("SELECT * FROM progress WHERE documentId = :docId AND ownerScope IN ('', :scope) ORDER BY (ownerScope = :scope) DESC LIMIT 1")
    suspend fun findVisible(docId: Long, scope: String): ProgressEntity?

    @Query("SELECT * FROM progress WHERE documentId = :docId AND ownerScope IN ('', :scope) ORDER BY (ownerScope = :scope) DESC LIMIT 1")
    fun observeByDocument(docId: Long, scope: String = ""): Flow<ProgressEntity?>

    /** Legacy/guest work remains visible until this account has its own position; never uploaded implicitly. */
    @Query("SELECT p.* FROM progress p WHERE p.ownerScope = :scope OR (p.ownerScope = '' AND NOT EXISTS (SELECT 1 FROM progress own WHERE own.documentId = p.documentId AND own.ownerScope = :scope))")
    fun observeVisible(scope: String): Flow<List<ProgressEntity>>

    @Query("SELECT * FROM progress WHERE ownerScope = :scope AND localUpdatedAt > syncedAt")
    suspend fun dirty(scope: String = ""): List<ProgressEntity>

    @Query("SELECT * FROM progress WHERE ownerScope = :scope")
    suspend fun ownedBy(scope: String): List<ProgressEntity>

    @Query("UPDATE progress SET syncedAt = :syncedAt WHERE documentId = :documentId AND ownerScope = :scope")
    suspend fun markSynced(documentId: Long, syncedAt: Long, scope: String = "")

    /** Only the exact submitted row can be acknowledged, including an equal-clock edit. */
    @Transaction
    suspend fun markSyncedIfUnchanged(snapshot: ProgressEntity) {
        if (findByDocument(snapshot.documentId, snapshot.ownerScope) == snapshot) {
            markSynced(snapshot.documentId, snapshot.localUpdatedAt, snapshot.ownerScope)
        }
    }

    /** A whole page as one write, so the screens that watch positions refresh once. Books removed meanwhile are skipped. */
    @Transaction
    suspend fun applyPulled(page: List<ProgressEntity>) {
        val present = documentIds().toSet()
        page.forEach { if (it.documentId in present) applyPulledIfNewer(it) }
    }

    @Transaction
    suspend fun applyPulledIfNewer(incoming: ProgressEntity) {
        val existing = findByDocument(incoming.documentId, incoming.ownerScope)
        if (existing != null && (existing.updatedAt > incoming.updatedAt ||
            (existing.updatedAt == incoming.updatedAt && existing.localUpdatedAt > existing.syncedAt))) return
        val same = existing?.locator == incoming.locator
        val remember = existing != null && !same && existing.userPosition && existing.locator.isNotBlank()
        val next = incoming.copy(
            id = existing?.id ?: 0L,
            previousLocator = if (remember) existing?.locator else existing?.previousLocator,
            previousPercent = if (remember) existing?.percent else existing?.previousPercent,
            previousUntil = if (remember) System.currentTimeMillis() + 7 * 86_400_000L else existing?.previousUntil,
            userPosition = same && existing?.userPosition == true,
        )
        if (next != existing) upsert(next)
    }

    @Query("UPDATE progress SET previousLocator = NULL, previousPercent = NULL, previousUntil = NULL WHERE previousUntil <= :now")
    suspend fun expireHistory(now: Long)

    @Query("UPDATE progress SET previousLocator = NULL, previousPercent = NULL, previousUntil = NULL WHERE ownerScope = :scope AND documentId = :documentId")
    suspend fun dismissHistory(documentId: Long, scope: String)

    /** All local mutations advance the actual wire clock, atomically with the write. */
    @Transaction
    suspend fun saveLocal(incoming: ProgressEntity): ProgressEntity {
        val existing = findByDocument(incoming.documentId, incoming.ownerScope)
        val time = maxOf(1L, incoming.updatedAt, (existing?.updatedAt ?: -1L) + 1)
        val saved = incoming.copy(id = existing?.id ?: 0L, updatedAt = time, localUpdatedAt = time, syncedAt = 0L,
            userPosition = incoming.locator.isNotBlank(),
            previousLocator = null, previousPercent = null, previousUntil = null)
        upsert(saved)
        return saved
    }

    @Query("SELECT MAX(updatedAt) FROM progress WHERE ownerScope IN ('', :scope)")
    suspend fun maxUpdatedAt(scope: String = ""): Long?

    @Transaction
    suspend fun markAbandoned(documentId: Long, now: Long, scope: String = "") {
        val existing = findVisible(documentId, scope)
        saveLocal((existing ?: ProgressEntity(documentId = documentId, locator = "", percent = 0.0,
            updatedAt = now, localUpdatedAt = now, syncedAt = 0L)).copy(
            id = 0L, ownerScope = scope, updatedAt = now, finishedAt = null, abandonedAt = now))
    }

    @Transaction
    suspend fun unmarkAbandoned(documentId: Long, now: Long, scope: String = "") {
        val existing = findVisible(documentId, scope) ?: return
        saveLocal(existing.copy(id = 0L, ownerScope = scope, updatedAt = now, abandonedAt = null))
    }

    /** Explicit guest import copies positions; signing in by itself never transfers ownership. */
    @Transaction
    suspend fun importGuest(scope: String, documentIds: List<Long>) {
        require(scope.isNotEmpty())
        for (row in ownedBy("").filter { it.documentId in documentIds }) {
            val existing = findByDocument(row.documentId, scope)
            if (existing == null || row.updatedAt > existing.updatedAt) {
                upsert(row.copy(id = existing?.id ?: 0L, ownerScope = scope, syncedAt = 0L,
                    previousLocator = null, previousPercent = null, previousUntil = null, userPosition = true))
            }
        }
    }

    @Transaction
    suspend fun transferOwnership(previousScopes: List<String>, scope: String) {
        require(scope.isNotEmpty())
        for (previous in previousScopes.filter { it != scope }) {
            for (row in ownedBy(previous)) {
                val existing = findByDocument(row.documentId, scope)
                if (existing == null || row.updatedAt > existing.updatedAt) {
                    // The linked account acquires the current position only. The optional
                    // local history belongs to its original owner until it expires.
                    upsert(row.copy(id = existing?.id ?: 0L, ownerScope = scope, syncedAt = 0L,
                        previousLocator = null, previousPercent = null, previousUntil = null))
                }
            }
        }
    }
}
