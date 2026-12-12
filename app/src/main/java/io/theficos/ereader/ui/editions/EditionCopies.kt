package io.theficos.ereader.ui.editions

import android.content.SharedPreferences
import androidx.room.withTransaction
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.data.local.db.HighlightEntity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

internal data class CopyReceipt(val key: String, val copyId: String, val revision: String)

// A server acknowledgement can change syncedAt. An independent edit must invalidate Undo.
private fun HighlightEntity.revision() = digest(JsonArray(listOf(
    id, metadataId, contentHash, identityHashVersion.toString(), locator, text, colour, bookTitle,
    bookAuthor, createdAt.toString(), updatedAt.toString(), deletedAt?.toString(), ownerScope, comment,
    commentCleared.toString(),
).map { JsonPrimitive(it) }).toString())

private fun HighlightEntity.matches(mark: Highlight) =
    id == mark.id && contentHash == mark.identity.contentHash && locator == mark.locator &&
        text == mark.text && updatedAt == mark.updatedAt && colour == mark.colour.name &&
        comment == mark.comment && deletedAt == null

/** Owner-bound receipts contain only IDs and fingerprints. The original annotation is never mutated. */
internal class EditionCopies(
    private val db: EReaderDatabase,
    private val receipts: SharedPreferences,
    private val currentOwner: () -> String,
    private val changed: () -> Unit,
) {
    fun key(owner: String, source: Highlight, target: Document) =
        digest(owner) + ":" + digest(listOf(source.id, source.identity.contentHash, target.identity.contentHash).joinToString("|"))

    fun history(owner: String): List<CopyReceipt> {
        val prefix = digest(owner) + ":"
        return receipts.all.mapNotNull { (key, value) ->
            if (!key.startsWith(prefix) || value !is String) null
            else CopyReceipt(key, value.substringBefore(":"), value.substringAfter(":"))
        }
    }

    suspend fun accept(owner: String, source: Document, target: Document, reviewed: EditionMatch): CopyReceipt =
        withContext(Dispatchers.IO) {
            require(currentOwner() == owner && reviewed.locator != null)
            // Files may have been replaced while the review was open.
            require(compareEditions(source, target, listOf(reviewed.mark)).single() == reviewed)
            val receipt = db.withTransaction {
                fun requireOwner() = check(currentOwner() == owner)
                requireOwner()
                val dao = db.highlightDao()
                val original = checkNotNull(dao.findById(reviewed.mark.id, owner))
                require(original.matches(reviewed.mark))
                require(db.documentDao().findById(source.id)?.contentHash == original.contentHash)
                val destination = checkNotNull(db.documentDao().findById(target.id))
                require(destination.contentHash == target.identity.contentHash && destination.localPath == target.localPath)
                val key = key(owner, reviewed.mark, target)
                val previous = receipts.getString(key, null)?.substringBefore(":")
                if (previous != null) dao.findById(previous, owner)?.let { require(it.deletedAt != null) }
                val now = System.currentTimeMillis()
                val copy = original.copy(
                    id = UUID.randomUUID().toString(), metadataId = destination.metadataId,
                    contentHash = destination.contentHash, identityHashVersion = destination.identityHashVersion,
                    locator = reviewed.locator, bookTitle = destination.title, bookAuthor = destination.author,
                    createdAt = now, updatedAt = now, syncedAt = null, commentCleared = false,
                )
                dao.insert(copy)
                val result = CopyReceipt(key, copy.id, copy.revision())
                // Persist before the Room commit. A stale receipt cannot authorize a different row.
                check(receipts.edit().putString(key, result.copyId + ":" + result.revision).commit())
                requireOwner()
                result
            }
            changed()
            receipt
        }

    suspend fun undo(owner: String, receipt: CopyReceipt) = withContext(Dispatchers.IO) {
        db.withTransaction {
            require(currentOwner() == owner && receipt in history(owner))
            val dao = db.highlightSyncDao()
            val row = checkNotNull(dao.find(owner, receipt.copyId))
            require(row.deletedAt == null && row.revision() == receipt.revision)
            val now = maxOf(System.currentTimeMillis(), row.updatedAt + 1)
            dao.put(row.copy(deletedAt = now, updatedAt = now, syncedAt = null))
            check(currentOwner() == owner)
        }
        changed()
    }
}
