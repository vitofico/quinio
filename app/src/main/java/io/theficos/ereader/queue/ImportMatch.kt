package io.theficos.ereader.queue

import io.theficos.ereader.core.metadata.Isbn
import io.theficos.ereader.core.metadata.MetadataBundle
import java.text.Normalizer

private val punctuation = Regex("[^\\p{L}\\p{N}]+")
private val accents = Regex("\\p{M}+")

private fun String?.key(): String = Normalizer.normalize(orEmpty().lowercase(), Normalizer.Form.NFD)
    .replace(accents, "").replace(punctuation, " ").trim()

private fun String?.authorKey(): String {
    val parts = orEmpty().split(',')
    return if (parts.size == 2) (parts[1] + " " + parts[0]).key() else key()
}

// Match only explicit store handoffs. An edition conflict must not fall through to a title match.
internal fun QueueState.importMatch(metadata: MetadataBundle): QueueItem? {
    val waiting = items.filter { it.status == QueueStatus.AWAITING_IMPORT && it.hash == null }
    val isbn = Isbn.toIsbn13(metadata.isbn)
    if (isbn != null) {
        val exact = waiting.filter { isbn in it.importIsbns }
        if (exact.isNotEmpty()) return exact.singleOrNull()
    }
    val title = metadata.title.key()
    val author = metadata.author.authorKey()
    if (title.isBlank() || author.isBlank()) return null
    return waiting.singleOrNull {
        (isbn == null || it.importIsbns.isEmpty()) && it.title.key() == title && it.author.authorKey() == author
    }
}
