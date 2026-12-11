package io.theficos.ereader.ui.settings

import androidx.room.withTransaction
import io.theficos.ereader.data.local.db.EReaderDatabase
import java.io.File
import java.nio.file.Files
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class StorageOwner(val scope: String, val memoryKey: String, val catalogs: Map<String, String>)
enum class StorageProtection { ACCOUNT, OTHER_READER, PENDING, READING, ACTIVE, NO_SOURCE, NOT_SHARED, OUTSIDE_LIBRARY }
data class StorageBook(val id: Long, val title: String, val path: String, val bytes: Long, val lastUsedAt: Long,
    val source: String?, val protection: StorageProtection?)
data class StorageBudgetPreview(val ownerScope: String?, val books: List<StorageBook>) {
    fun suggest(bytes: Long): Set<Long> {
        var selected = 0L
        return books.asSequence().filter { it.protection == null && it.bytes > 0 }.sortedBy { it.lastUsedAt }
            .takeWhile { selected < bytes }.onEach { selected += it.bytes }.map { it.id }.toSet()
    }
}
data class StorageReclaimed(val bytes: Long, val books: Int)

/** Retains every database row. Only recoverable EPUB bytes are eligible, never annotations or another reader's file. */
class DownloadStorageBudget(
    private val db: EReaderDatabase,
    private val booksDir: File,
    private val owner: () -> StorageOwner?,
    private val active: () -> Set<Long>,
) {
    suspend fun preview(): StorageBudgetPreview = withContext(Dispatchers.IO) { inventory(owner()) }

    private suspend fun inventory(account: StorageOwner?): StorageBudgetPreview {
        val documents = db.documentDao().allDocuments()
        val progress = db.progressDao().ownedBy(account?.scope.orEmpty()).associateBy { it.documentId }
        val pendingHighlights = db.highlightSyncDao().ownedBy(account?.scope.orEmpty())
            .filter { it.syncedAt == null || it.syncedAt != it.updatedAt }.map { it.contentHash }.toSet()
        val states = db.librarySyncStateDao().forOwner(account?.scope.orEmpty()).associateBy { it.contentHash }
        val otherReaders = if (account == null) emptySet() else
            db.documentDao().storageProtectedHashes(account.scope, account.memoryKey).toSet()
        val open = active()
        val root = booksDir.canonicalFile
        return StorageBudgetPreview(account?.scope, documents.map { doc ->
            val file = File(doc.localPath)
            val local = file.canonicalFile.parentFile == root && !Files.isSymbolicLink(file.toPath())
            val position = progress[doc.id]
            val source = doc.catalogId?.let { account?.catalogs?.get(it) }
            val reason = when {
                account == null -> StorageProtection.ACCOUNT
                !local -> StorageProtection.OUTSIDE_LIBRARY
                doc.id in open -> StorageProtection.ACTIVE
                doc.contentHash in otherReaders -> StorageProtection.OTHER_READER
                (position != null && position.localUpdatedAt > position.syncedAt) || doc.contentHash in pendingHighlights -> StorageProtection.PENDING
                position != null && position.percent > 0 && position.finishedAt == null && position.abandonedAt == null -> StorageProtection.READING
                source == null || doc.downloadUrl.toHttpUrlOrNull() == null -> StorageProtection.NO_SOURCE
                states[doc.contentHash]?.let { !it.removed && !it.readdPending } != true -> StorageProtection.NOT_SHARED
                else -> null
            }
            StorageBook(doc.id, doc.title, doc.localPath, if (local && file.isFile) file.length() else 0,
                maxOf(doc.downloadedAt, position?.updatedAt ?: 0), source, reason)
        })
    }

    suspend fun reclaim(preview: StorageBudgetPreview, ids: Set<Long>): StorageReclaimed = withContext(Dispatchers.IO) {
        var bytes = 0L
        var books = 0
        // Lock database mutations while rechecking ownership/pending rows and unlinking each file.
        db.withTransaction {
            val account = owner()
            check(account?.scope == preview.ownerScope && account != null) { "Account changed" }
            val reviewed = preview.books.associateBy { it.id }
            for (book in inventory(account).books.filter { it.id in ids && it.protection == null }) {
                val previous = reviewed[book.id] ?: continue
                if (previous.path != book.path || previous.bytes != book.bytes || previous.protection != null) continue
                if (owner()?.scope != account.scope || book.id in active()) continue
                val file = File(book.path)
                if (file.isFile && file.delete() && !file.exists()) { bytes += book.bytes; books++ }
            }
        }
        StorageReclaimed(bytes, books)
    }
}

data class StorageBudgetUiState(val preview: StorageBudgetPreview? = null, val busy: Boolean = false,
    val reclaimed: StorageReclaimed? = null, val failed: Boolean = false)
