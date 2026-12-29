package io.theficos.ereader.data.local

import io.theficos.ereader.core.model.CURRENT_IDENTITY_HASH_VERSION
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.local.db.DocumentDao
import io.theficos.ereader.data.local.db.DocumentEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.io.File

class DocumentRepository(
    private val dao: DocumentDao,
    private val progressScopes: Flow<String> = flowOf(""),
    private val removalScope: () -> String = { "" },
    private val memoryScope: () -> String = { "" },
) {

    fun observeLibrary(): Flow<List<Document>> =
        dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    /**
     * Books eligible for the library home "Continue your series" shelf: any book
     * the user has not finished and barely (or not at all) started, where some
     * other book in the same `seriesName` (case-insensitive) has a finish.
     *
     * Capped at [SERIES_CONTINUATION_MAX_ITEMS]; "barely started" is governed
     * by [SERIES_CONTINUATION_STARTED_THRESHOLD] on `progress.percent`.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSeriesContinuationCandidates(): Flow<List<Document>> = progressScopes.flatMapLatest { scope ->
        dao.observeSeriesContinuationCandidates(
            startedThreshold = SERIES_CONTINUATION_STARTED_THRESHOLD,
            maxItems = SERIES_CONTINUATION_MAX_ITEMS,
            scope = scope,
        ).map { rows -> rows.map { it.toDomain() } }
    }

    suspend fun findEdition(contentHash: String, version: Int): Document? =
        dao.findByContentHash(contentHash)?.takeIf { it.identityHashVersion == version }?.toDomain()

    suspend fun findByIdentity(identity: DocumentIdentity): Document? {
        identity.metadataId?.let { dao.findByMetadataId(it)?.let { return it.toDomain() } }
        // Post-download identity always carries a contentHash; pre-download identity
        // (catalog-preview) never reaches this DAO. The null branch is defensive.
        val hash = identity.contentHash ?: return null
        return dao.findByContentHash(hash)?.toDomain()
    }

    suspend fun findById(id: Long): Document? = dao.findById(id)?.toDomain()

    /**
     * Lookup an already-downloaded document by the OPDS `downloadUrl` we
     * stamped on it at download time. Used by the catalog detail view to
     * detect "user already owns this book" so the insight lookup can target
     * the LIBRARY identity (EPUB `dc:identifier` + content hash) instead of
     * the catalog's synthetic `opds-href:<sha>` identity — keeps both views
     * hitting the same `book_insights` row without needing a server-side
     * promote (which only fires on fresh downloads).
     */
    suspend fun findByDownloadUrl(url: String): Document? =
        dao.findByDownloadUrl(url)?.toDomain()

    /** Delete only an unchanged local copy with no pending or other-reader state. */
    suspend fun delete(document: Document): Boolean =
        deleteIfUnchanged(document, removalScope(), resetAt = null, localOnly = false)

    /** Delete only the acknowledged reset snapshot, never another reader's or a newer position. */
    suspend fun deleteAfterReset(
        document: Document, owner: String, resetAt: Long, localOnly: Boolean = false,
    ): Boolean = deleteIfUnchanged(document, owner, resetAt, localOnly)

    private suspend fun deleteIfUnchanged(
        document: Document, owner: String, resetAt: Long?, localOnly: Boolean,
    ): Boolean {
        val key = memoryScope()
        if (owner != removalScope()) return false
        if (dao.deleteForOwner(document.id, document.localPath, owner, key, resetAt, localOnly) != 1) {
            return false
        }
        runCatching { File(document.localPath).delete() }
        document.coverPath?.let { path -> runCatching { File(path).delete() } }
        return true
    }

    /**
     * Gives [id] a cover when it has none yet. Returns false when the row was removed or
     * already has a cover, so the caller can drop the file it just wrote.
     */
    suspend fun setCoverPathIfMissing(id: Long, coverPath: String): Boolean =
        dao.setCoverPathIfMissing(id, coverPath) > 0

    /** Points a book at a new copy of its file. False when something else moved it first. */
    suspend fun attachDownload(document: Document, path: String): Boolean =
        dao.attachDownload(document.id, document.localPath, path) == 1

    suspend fun insert(
        identity: DocumentIdentity,
        title: String,
        author: String?,
        downloadUrl: String,
        localPath: String,
        coverPath: String?,
        downloadedAt: Long,
        seriesName: String? = null,
        seriesIndex: Double? = null,
        identityHashVersion: Int = CURRENT_IDENTITY_HASH_VERSION,
        catalogId: String? = null,
    ): Long = dao.insert(DocumentEntity(
        metadataId = identity.metadataId,
        contentHash = requireNotNull(identity.contentHash) {
            "documents.content_hash is NOT NULL; the downloaded EPUB must have a sha256."
        },
        title = title,
        author = author,
        downloadUrl = downloadUrl,
        localPath = localPath,
        coverPath = coverPath,
        downloadedAt = downloadedAt,
        seriesName = seriesName?.takeIf { it.isNotBlank() },
        seriesIndex = seriesIndex,
        identityHashVersion = identityHashVersion,
        catalogId = catalogId,
    ))

    private fun DocumentEntity.toDomain(): Document = Document(
        id = id,
        identity = DocumentIdentity(
            metadataId = metadataId,
            contentHash = contentHash,
            identityHashVersion = identityHashVersion,
        ),
        title = title,
        author = author,
        downloadUrl = downloadUrl,
        localPath = localPath,
        coverPath = coverPath,
        downloadedAt = downloadedAt,
        seriesName = seriesName,
        seriesIndex = seriesIndex,
        identityHashVersion = identityHashVersion,
    )

    companion object {
        /** Per-tile cap on the "Continue your series" shelf — keeps the LazyRow bounded. */
        const val SERIES_CONTINUATION_MAX_ITEMS: Int = 12

        /**
         * Books with `progress.percent` below this threshold are treated as
         * "not really started" and remain eligible for the continuation shelf.
         * Tolerates an accidental open without burying the prompt.
         */
        const val SERIES_CONTINUATION_STARTED_THRESHOLD: Double = 0.05
    }
}
