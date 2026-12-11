package io.theficos.ereader.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** One deliberate pause per book/account. Device-local: never enters the sync outbox. */
@Entity(
    tableName = "memory_bookmarks",
    primaryKeys = ["contentHash", "accountKey"],
)
data class MemoryBookmark(
    val contentHash: String,
    val accountKey: String,
    val locator: String,
    val note: String,
    val passage: String,
    val updatedAt: Long,
)

@Dao
interface MemoryBookmarkDao {
    @Query("SELECT * FROM memory_bookmarks WHERE contentHash = :contentHash AND accountKey = :accountKey")
    fun observe(contentHash: String, accountKey: String): Flow<MemoryBookmark?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(bookmark: MemoryBookmark)

    /** The same reader under a new key, e.g. after their server changed address. */
    @Query("UPDATE OR IGNORE memory_bookmarks SET accountKey = :to WHERE accountKey = :from")
    suspend fun moveAccount(from: String, to: String)

    @Query("DELETE FROM memory_bookmarks WHERE contentHash = :contentHash AND accountKey = :accountKey")
    suspend fun remove(contentHash: String, accountKey: String)
}
