package io.theficos.ereader.taste

import io.theficos.ereader.core.metadata.LocalSpine
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.data.ai.BookDetails
import io.theficos.ereader.data.local.db.BookProgressRow
import io.theficos.ereader.data.local.db.ReadingSessionEntity
import io.theficos.ereader.ui.stats.ReadingActivitySync
import io.theficos.ereader.ui.stats.ReadingStatsRepository
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext

private val word = Regex("""\p{L}+""")
private val sentenceEnd = Regex("""[.!?…]+""")

// A coarse within-language proxy. No excerpts or per-word statistics leave this function.
internal fun sampledDifficulty(sample: String): String? {
    val words = word.findAll(sample).map { it.value.length }.toList()
    val sentences = sentenceEnd.findAll(sample).count()
    if (words.size < 150 || sentences < 3) return null
    val length = words.size.toDouble() / sentences
    val longWords = words.count { it >= 8 }.toDouble() / words.size
    val score = length.compareBand(13.0, 22.0) + longWords.compareBand(.12, .24)
    return when {
        score > 0 -> "advanced"
        score < 0 -> "light"
        else -> "standard"
    }
}

private fun Double.compareBand(low: Double, high: Double) = when {
    this <= low -> -1
    this >= high -> 1
    else -> 0
}

internal fun sample(file: File): String? = ZipFile(file).use { zip ->
    val spine = LocalSpine(zip)
    if (spine.size == 0) return@use null
    val text = listOf(spine.size / 3, spine.size / 2).distinct().joinToString(" ") {
        spine.bodyText(it)?.take(6000).orEmpty()
    }
    sampledDifficulty(text)
}

internal data class TastePick(val book: Document, val basedOn: Document, val sameAuthor: Boolean)

private data class Profile(val estimates: Map<String, TasteEstimate> = emptyMap(), val picks: List<TastePick> = emptyList())

private data class History(
    val rows: List<ReadingSessionEntity>, val progress: Map<String, BookProgressRow>,
    val counts: Map<String, Long>, val notes: Map<String, Int>,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal class TasteRepository(
    scope: CoroutineScope,
    documents: Flow<List<Document>>,
    details: Flow<Map<Long, BookDetails>>,
    stats: ReadingStatsRepository,
    sync: ReadingActivitySync,
    ratings: RatingStore,
    notes: (String) -> Flow<Map<String, Int>>,
    progress: (String) -> Flow<List<BookProgressRow>>,
    owners: Flow<Pair<String?, String>>,
    books: LocalInfoCache,
) {
    private val sessions = combine(stats.sessions, sync.state, sync::merged)
    // Collected only from a relevant screen.
    private val sharing = SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0)
    private val profile = owners.distinctUntilChanged().flatMapLatest { (owner, progressScope) ->
        val activity = combine(sessions, progress(progressScope), stats.wordCounts, notes(progressScope)) { rows, state, counts, marks ->
            History(rows, state.associateBy { it.bookKey }, counts.associate { it.bookKey to it.words }, marks)
        }
        combine(documents, details, activity, ratings.forOwner(owner)) { docs, info, history, votes ->
            val rows = history.rows.filter { it.owner == owner }
            // A new reader has neither estimates nor seeds for suggestions.
            if (rows.isEmpty() && votes.isEmpty()) return@combine Profile()
            val byHash = docs.mapNotNull { doc -> doc.identity.contentHash?.let { it to doc } }.toMap()
            val read = rows.mapTo(mutableSetOf()) { it.bookKey }
            val local = withContext(Dispatchers.IO) {
                books.retain(byHash.keys)
                try {
                    byHash.mapValues { (hash, doc) ->
                        ensureActive()
                        books.get(hash, File(doc.localPath), hash in read)
                    }
                } finally {
                    books.save()
                }
            }
            val inputs = byHash.map { (hash, doc) ->
                val progress = history.progress[hash]
                val known = info[doc.id]?.takeUnless { it.useOriginal }?.response?.book
                val own = local[hash]
                TasteBook(
                    bookKey = hash, subjects = (known?.subjects.orEmpty() + own?.subjects.orEmpty()).distinct(),
                    language = known?.language ?: own?.language, words = history.counts[hash],
                    progress = progress?.percent ?: 0.0, finished = progress?.finishedAt != null,
                    abandoned = progress?.abandonedAt != null, notes = history.notes[hash] ?: 0,
                    difficulty = own?.difficulty,
                )
            }
            val recorded = rows.map {
                TasteSession(it.bookKey, it.startedAt, it.utcOffsetSeconds, it.activeSeconds, it.progressionRead.takeUnless { _ -> it.id == 0L }, it.wordsRead)
            }
            val estimates = estimateTaste(inputs, recorded, votes)
            Profile(estimates, tastePicks(byHash, inputs, estimates, votes, read))
        }.onStart<Profile?> { emit(null) }
    }.flowOn(Dispatchers.Default).stateIn(scope, sharing, null)

    /** By book key; null until the first computation for this reader is done. */
    val estimates = profile.map { it?.estimates }.stateIn(scope, sharing, null)
    val picks = profile.map { it?.picks.orEmpty() }.stateIn(scope, sharing, emptyList())
}
