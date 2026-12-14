package io.theficos.ereader.queue

import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.data.opds.OpdsPublication
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
internal enum class QueueSource { LIBRARY, CATALOG, INSIGHTS, BOOK_INSIGHTS, SERIES }

@Serializable
internal enum class QueueStatus {
    PENDING, SEARCHING, DOWNLOADING, WAITING, UNAVAILABLE, CHOOSE, FAILED, AWAITING_IMPORT, READY
}

@Serializable
internal data class QueueEdition(
    val catalogId: String,
    val catalogName: String,
    val title: String,
    val author: String?,
    val url: String,
    val coverUrl: String? = null,
    val language: String? = null,
    val catalogKey: String,
) {
    override fun toString() = "QueueEdition(catalogId=$catalogId)"
}

@Serializable
internal data class QueueItem(
    val title: String,
    val author: String? = null,
    val id: String = UUID.randomUUID().toString(),
    val hash: String? = null,
    val edition: QueueEdition? = null,
    val rationale: String? = null,
    val sourceHash: String? = null,
    val source: QueueSource = QueueSource.LIBRARY,
    val status: QueueStatus = if (hash == null) QueueStatus.PENDING else QueueStatus.READY,
    val candidates: List<QueueEdition> = emptyList(),
    val progress: Int? = null, // percent, null for unknown length
    val attempts: Int = 0,
    val nextAttemptAt: Long = 0,
    val wasUnavailable: Boolean = false,
    val protectedEpub: Boolean = false,
    val importIsbns: List<String> = emptyList(),
)

@Serializable
internal data class QueueState(
    val items: List<QueueItem> = emptyList(),
    val paused: Boolean = false,
    val wifiOnly: Boolean = false,
)

internal fun queueCatalogKey(catalog: SavedCatalog): String {
    val endpoint = catalog.catalog
    val value = listOf(catalog.id, endpoint?.baseUrl, endpoint?.username.orEmpty()).joinToString("\u0000")
    return MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}

internal fun queueEdition(catalog: SavedCatalog, pub: OpdsPublication) = QueueEdition(
    catalog.id, catalog.name, pub.title, pub.author, pub.epubDownloadHref,
    pub.coverUrl, language = pub.language, catalogKey = queueCatalogKey(catalog),
)

// SideloadImporter sweeps *.epub.part on startup. A queued transfer must survive that sweep.
internal fun queueTransferName(id: String) = "$id.queued"
