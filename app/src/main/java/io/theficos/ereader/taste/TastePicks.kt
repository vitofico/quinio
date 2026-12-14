package io.theficos.ereader.taste

import io.theficos.ereader.core.model.Document

// Keep the evidence for each match so the reader can see why a title surfaced.
internal fun tastePicks(
    documents: Map<String, Document>,
    books: List<TasteBook>,
    estimates: Map<String, TasteEstimate>,
    votes: Map<String, Int>,
    read: Set<String>,
): List<TastePick> {
    data class Source(val book: Document, val strength: Int)
    val authors = mutableMapOf<String, Source>()
    val topics = mutableMapOf<String, Source>()
    fun String?.normalized() = this?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    fun TasteBook.topics() = subjects.mapNotNull { it.normalized() }.distinct()
    for (book in books) {
        val key = book.bookKey
        val doc = documents[key] ?: continue
        val estimate = estimates[key]
        val strength = votes[key]?.let { if (it >= 4) it * 25 else 0 }
            ?: estimate?.appreciation?.takeIf { it >= 75 && estimate.confidence >= 50 } ?: 0
        if (strength == 0) continue
        val source = Source(doc, strength)
        doc.author.normalized()?.let { if ((authors[it]?.strength ?: 0) < strength) authors[it] = source }
        for (topic in book.topics()) if ((topics[topic]?.strength ?: 0) < strength) topics[topic] = source
    }
    if (authors.isEmpty() && topics.isEmpty()) return emptyList()
    return books.mapNotNull { book ->
        val key = book.bookKey
        if (key in read || key in votes || book.finished || book.abandoned || book.progress > 0) return@mapNotNull null
        val doc = documents[key] ?: return@mapNotNull null
        val author = authors[doc.author.normalized()]
        val matches = book.topics().mapNotNull { topics[it] }
        val source = author ?: matches.maxByOrNull { it.strength } ?: return@mapNotNull null
        if (source.book.title.normalized() == doc.title.normalized()) return@mapNotNull null
        val score = source.strength + (if (author != null) 30 else 0) + matches.size.coerceAtMost(3) * 5
        score to TastePick(doc, source.book, author != null)
    }.sortedByDescending { it.first }.map { it.second }
}
