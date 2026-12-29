package io.theficos.ereader.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Account shelf membership survives removing the device's EPUB and its document row. */
@Entity(tableName = "library_sync_state", primaryKeys = ["ownerScope", "contentHash"])
data class LibrarySyncState(
    val ownerScope: String,
    val contentHash: String,
    val removed: Boolean = false,
    val readdPending: Boolean = false,
    val conflictFingerprint: String? = null,
)

@Dao
interface LibrarySyncStateDao {
    @Query("SELECT * FROM library_sync_state WHERE ownerScope = :scope")
    fun observe(scope: String): Flow<List<LibrarySyncState>>

    @Query("SELECT * FROM library_sync_state WHERE ownerScope = :scope")
    suspend fun forOwner(scope: String): List<LibrarySyncState>

    @Query("SELECT * FROM library_sync_state WHERE ownerScope = :scope AND contentHash = :hash")
    suspend fun find(scope: String, hash: String): LibrarySyncState?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(state: LibrarySyncState)

    @Transaction
    suspend fun markRemoved(scope: String, hash: String) {
        val current = find(scope, hash)
        if (current?.readdPending != true && current?.removed != true) put((current ?: LibrarySyncState(scope, hash)).copy(removed = true))
    }

    /** Positive evidence only. A partial response cannot re-add a missing book. */
    @Query("""
        UPDATE library_sync_state SET removed = 0
        WHERE ownerScope = :scope AND contentHash IN (:hashes)
        AND removed = 1 AND readdPending = 0
    """)
    suspend fun markActive(scope: String, hashes: List<String>)

    @Transaction
    suspend fun recordConflict(scope: String, hash: String, fingerprint: String, submitted: LibrarySyncState?) {
        val current = find(scope, hash)
        if (current == submitted) put((current ?: LibrarySyncState(scope, hash)).copy(conflictFingerprint = fingerprint))
    }

    @Transaction
    suspend fun acknowledge(scope: String, hash: String, submitted: LibrarySyncState?) {
        val current = find(scope, hash)
        if (current != submitted) return
        // Rewriting an equal row would still wake everything that observes the shelf, once per book.
        val next = LibrarySyncState(scope, hash)
        if (current != next) put(next)
    }

    @Transaction
    suspend fun requestReadd(scope: String, hash: String) {
        require(scope.isNotEmpty())
        put((find(scope, hash) ?: LibrarySyncState(scope, hash)).copy(removed = false, readdPending = true, conflictFingerprint = null))
    }
}
