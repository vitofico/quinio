package io.theficos.ereader.ui.library

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.data.ai.BookRecDto
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.QueueSource
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.queue.matchesRecommendation
import io.theficos.quire.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class Recommendation(
    val title: String,
    val author: String?,
    val source: QueueSource,
    val rationale: String?,
    val local: Document?,
    val sourceHash: String? = null,
) {
    // The profile can include books from another device, or files removed to save space.
    fun toQueueItem(): QueueItem = QueueItem(
        title = title.trim(),
        author = author?.trim()?.ifBlank { null },
        source = source,
        sourceHash = sourceHash,
        rationale = rationale?.trim()?.ifBlank { null },
        hash = local?.takeIf { File(it.localPath).isFile }?.identity?.contentHash,
    )
}

internal fun BookRecDto.recommendation(books: List<Document>): Recommendation {
    val id = identity?.takeIf { sourceType == "in_library" }
    val local = when {
        id?.contentHash != null -> books.firstOrNull { it.identity.contentHash == id.contentHash }
        id?.metadataId != null -> books.singleOrNull { it.identity.metadataId == id.metadataId }
        else -> null
    }
    return Recommendation(title, author, QueueSource.INSIGHTS, rationale, local)
}

internal class RecommendationQueue(
    val books: List<Document>,
    val items: List<QueueItem>,
    val add: (Recommendation) -> Unit,
    val open: () -> Unit,
)

@Composable
internal fun recommendationQueue(
    store: QueueStore,
    books: List<Document>,
    onOpenQueue: () -> Unit,
): RecommendationQueue {
    val state by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    return RecommendationQueue(books, state.items, { recommendation ->
        scope.launch {
            val item = withContext(Dispatchers.IO) { recommendation.toQueueItem() }
            store.add(item)
        }
    }, onOpenQueue)
}

@Composable
internal fun RecommendationQueueButton(
    recommendation: Recommendation,
    queue: RecommendationQueue,
    compact: Boolean = false,
) {
    if (recommendation.title.isBlank()) return
    val queued = queue.items.any {
        it.matchesRecommendation(recommendation.title, recommendation.author, recommendation.local?.identity?.contentHash)
    }
    val action = { if (queued) queue.open() else queue.add(recommendation) }
    val description = stringResource(
        if (queued) R.string.queue_open_named else R.string.queue_add_named,
        recommendation.title,
    )
    if (compact) {
        IconButton(onClick = action) {
            Icon(if (queued) Icons.Filled.Check else Icons.Outlined.BookmarkAdd, description)
        }
    } else {
        TextButton(onClick = action, modifier = Modifier.semantics { contentDescription = description }) {
            Text(stringResource(if (queued) R.string.queue_added else R.string.queue_add))
        }
    }
}
