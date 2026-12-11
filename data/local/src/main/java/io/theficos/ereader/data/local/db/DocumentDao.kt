package io.theficos.ereader.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DocumentDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(doc: DocumentEntity): Long

    @Update
    suspend fun update(doc: DocumentEntity)

    @Query("SELECT * FROM documents WHERE metadataId = :id LIMIT 1")
    suspend fun findByMetadataId(id: String): DocumentEntity?

    @Query("SELECT * FROM documents WHERE contentHash = :hash LIMIT 1")
    suspend fun findByContentHash(hash: String): DocumentEntity?

    @Query("SELECT * FROM documents WHERE downloadUrl = :url LIMIT 1")
    suspend fun findByDownloadUrl(url: String): DocumentEntity?

    @Query("SELECT * FROM documents WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): DocumentEntity?

    @Query("SELECT * FROM documents")
    suspend fun allDocuments(): List<DocumentEntity>

    @Query("""
        SELECT contentHash FROM highlights WHERE ownerScope != :scope
        UNION SELECT contentHash FROM memory_bookmarks WHERE accountKey != :memoryKey
        UNION SELECT contentHash FROM library_sync_state WHERE ownerScope != :scope
        UNION SELECT d.contentHash FROM documents d JOIN progress p ON p.documentId = d.id WHERE p.ownerScope != :scope
    """)
    suspend fun storageProtectedHashes(scope: String, memoryKey: String): List<String>

    @Query("UPDATE documents SET localPath = :path WHERE id = :id AND localPath = :previousPath")
    suspend fun attachDownload(id: Long, previousPath: String, path: String): Int

    @Query("SELECT * FROM documents ORDER BY downloadedAt DESC")
    fun observeAll(): Flow<List<DocumentEntity>>

    /**
     * "Continue your series" candidates for PR8's library-home shelf.
     *
     * A candidate is any book where:
     *   - the book itself has a non-empty `seriesName`,
     *   - the user has neither finished, abandoned nor meaningfully started it
     *     (no progress row, or `percent < startedThreshold` with `finishedAt` and
     *     `abandonedAt` both NULL),
     *   - at least one other book in the same `seriesName` (case-insensitive)
     *     has a `progress.finishedAt` set.
     *
     * Order: series whose latest finish is most recent first, then ascending
     * `seriesIndex` within a series, with NULL indices pushed to the end and a
     * stable title/id tiebreaker.
     */
    @Query(
        """
        WITH finished_series AS (
            SELECT sibling.seriesName       AS seriesName,
                   MAX(sp.finishedAt)       AS lastFinishedAt
            FROM documents AS sibling
            JOIN progress  AS sp ON sp.documentId = sibling.id
            WHERE sibling.seriesName IS NOT NULL
              AND sibling.seriesName != ''
              AND sp.finishedAt IS NOT NULL
              AND (sp.ownerScope = :scope OR (sp.ownerScope = '' AND NOT EXISTS (
                  SELECT 1 FROM progress own WHERE own.documentId = sibling.id AND own.ownerScope = :scope)))
            GROUP BY sibling.seriesName COLLATE NOCASE
        )
        SELECT d.*
        FROM documents AS d
        JOIN finished_series fs
          ON fs.seriesName = d.seriesName COLLATE NOCASE
        WHERE d.seriesName IS NOT NULL
          AND d.seriesName != ''
          AND NOT EXISTS (
              SELECT 1 FROM progress AS p
              WHERE p.documentId = d.id
                AND (p.ownerScope = :scope OR (p.ownerScope = '' AND NOT EXISTS (
                    SELECT 1 FROM progress own WHERE own.documentId = d.id AND own.ownerScope = :scope)))
                AND (p.finishedAt IS NOT NULL
                     OR p.abandonedAt IS NOT NULL
                     OR p.percent >= :startedThreshold)
          )
        ORDER BY
          fs.lastFinishedAt DESC,
          (d.seriesIndex IS NULL) ASC,
          d.seriesIndex ASC,
          d.title COLLATE NOCASE ASC,
          d.id ASC
        LIMIT :maxItems
        """
    )
    fun observeSeriesContinuationCandidates(
        startedThreshold: Double,
        maxItems: Int,
        scope: String = "",
    ): Flow<List<DocumentEntity>>

    @Query("""
        DELETE FROM documents WHERE id = :id AND EXISTS (
            SELECT 1 FROM progress p WHERE p.documentId = :id AND p.ownerScope = :owner
            AND p.updatedAt = :resetAt AND p.locator = '' AND p.percent = 0
            AND p.finishedAt IS NULL AND p.abandonedAt IS NULL
            AND ((:localOnly AND :owner = '') OR p.syncedAt >= p.localUpdatedAt)
        ) AND NOT EXISTS (SELECT 1 FROM progress other WHERE other.documentId = :id AND other.ownerScope != :owner)
    """)
    suspend fun deleteAfterReset(id: Long, owner: String, resetAt: Long, localOnly: Boolean): Int

    @Query("""
        DELETE FROM documents WHERE id = :id AND localPath = :path
        AND NOT EXISTS (SELECT 1 FROM progress p WHERE p.documentId = :id
            AND (p.ownerScope != :scope OR (p.localUpdatedAt > p.syncedAt AND :scope != '')))
        AND NOT EXISTS (SELECT 1 FROM highlights h WHERE h.contentHash = documents.contentHash
            AND (h.ownerScope != :scope OR ((h.syncedAt IS NULL OR h.syncedAt != h.updatedAt) AND :scope != '')))
        AND NOT EXISTS (SELECT 1 FROM memory_bookmarks m WHERE m.contentHash = documents.contentHash AND m.accountKey != :memoryKey)
        AND NOT EXISTS (SELECT 1 FROM library_sync_state s WHERE s.contentHash = documents.contentHash AND s.ownerScope != :scope)
    """)
    suspend fun deleteForOwner(id: Long, path: String, scope: String, memoryKey: String): Int

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query("DELETE FROM documents")
    suspend fun deleteAll()

    /**
     * Rows that haven't been uploaded to `/library/v1/items` yet. The uploader
     * walks these on each app start and after every new download. Returns
     * newest-first so the user-facing book they just downloaded reaches the
     * server before the long tail of pre-existing backlog.
     */
    @Query("SELECT * FROM documents WHERE librarySyncedAt IS NULL ORDER BY downloadedAt DESC, id DESC")
    suspend fun findUnsyncedToLibrary(): List<DocumentEntity>

    @Query("UPDATE documents SET librarySyncedAt = :at WHERE id = :id")
    suspend fun markLibrarySynced(id: Long, at: Long)

    /** Sets a cover on a row that has none. Returns 0 when the row is gone or already has one. */
    @Query("UPDATE documents SET coverPath = :coverPath WHERE id = :id AND coverPath IS NULL")
    suspend fun setCoverPathIfMissing(id: Long, coverPath: String): Int

    /** Books from catalog [from] now come from [to]: the same catalog under the account's id. */
    @Query("UPDATE documents SET catalogId = :to WHERE catalogId = :from")
    suspend fun replaceCatalogId(from: String, to: String)
}
