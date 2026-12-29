package io.theficos.ereader.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

import kotlinx.coroutines.flow.Flow

fun progressSyncKey(scope: String) = if (scope.isEmpty()) "progress" else "progress:$scope"

/** Where the time of an account's last completed insight sync is kept. */
fun insightSyncKey(scope: String) = "insights:$scope"

@Dao
interface SyncStateDao {
    @Query("SELECT lastPulledAt FROM sync_state WHERE tableName = :tableName")
    suspend fun lastPulled(tableName: String): Long?

    @Query("SELECT lastPulledAt FROM sync_state WHERE tableName = :tableName")
    fun observeLastPulled(tableName: String): Flow<Long?>

    @Query("DELETE FROM sync_state WHERE tableName = :key")
    suspend fun clear(key: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun set(state: SyncStateEntity)

    @androidx.room.Transaction
    suspend fun recordProgress(key: String, serverTime: Long, cursor: Long?, documents: Long) {
        set(SyncStateEntity(key, serverTime))
        set(SyncStateEntity("$key:documents", documents))
        if (cursor != null) set(SyncStateEntity("$key:cursor", cursor)) else clear("$key:cursor")
    }

    /** The last insight a sync delivered: when it was made, in microseconds as the server counts, and its id there. */
    @androidx.room.Transaction
    suspend fun recordInsightCursor(key: String, generatedAtMicros: Long, id: Long) {
        set(SyncStateEntity("$key:cursor_time", generatedAtMicros))
        set(SyncStateEntity("$key:cursor_id", id))
    }

    @androidx.room.Transaction
    suspend fun insightCursor(key: String): Pair<Long, Long>? {
        return (lastPulled("$key:cursor_time") ?: return null) to (lastPulled("$key:cursor_id") ?: return null)
    }

    @Query("DELETE FROM sync_state")
    suspend fun clearAll()
}
