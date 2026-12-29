package io.theficos.ereader.taste

import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

internal data class TasteBook(
    val bookKey: String,
    val subjects: List<String> = emptyList(),
    val language: String? = null,
    val words: Long? = null,
    val progress: Double = 0.0,
    val finished: Boolean = false,
    val abandoned: Boolean = false,
    val notes: Int = 0,
    val difficulty: String? = null,
)

/** Foreground activity only. Jumps never count towards progressionRead. */
internal data class TasteSession(
    val bookKey: String,
    val startedAt: Long,
    val utcOffsetSeconds: Int,
    val activeSeconds: Long,
    /** Synced session summaries may have no recorded progression. */
    val progressionRead: Double?,
    val wordsRead: Long? = null,
)

internal enum class TasteGenre {
    FICTION, ESSAY, MANUAL, BIOGRAPHY, PHILOSOPHY, SCIENCE, HISTORY, REFERENCE, OTHER,
}

internal enum class TasteReason {
    INSUFFICIENT, RETURNS, PREFERRED, LESS_CHOSEN, LONG_SESSIONS, SHORT_SESSIONS,
    CONTINUITY, INTERRUPTED, FINISHED, ABANDONED, PACE, NOTES, REREADING, REFERENCE, CALIBRATED,
}

internal data class TasteEstimate(
    val engagement: Int?,
    val appreciation: Int?,
    /** Coverage of the available evidence, never a probability that the estimate is correct. */
    val confidence: Int,
    val reasons: List<TasteReason>,
    /** Number of usable ratings excluding this book. */
    val calibrationCount: Int,
    val genre: TasteGenre,
    val difficulty: String?,
    val language: String? = null,
)

private val genrePrefixes = listOf(
    TasteGenre.REFERENCE to "referenc dizionar diction enciclop encyclop worterbuch lexik atlas consultaz",
    TasteGenre.MANUAL to "manual handbook handbuch textbook guida guide guia ratgeber didatt",
    TasteGenre.FICTION to "fiction narrativa novel stories tales fantasy thriller mystery giallo krimi policier cuento raccon",
    TasteGenre.BIOGRAPHY to "biogra memoir autobiogr memorie",
    TasteGenre.PHILOSOPHY to "philosof philosoph filosof",
    TasteGenre.SCIENCE to "scien cienc wissenschaft fisic physic math matemat biolog chem chimic informatic",
    TasteGenre.HISTORY to "histor storia storic storiogr geschicht",
    TasteGenre.ESSAY to "essay sagg essai ensayo sachbuch nonfiction",
).map { (genre, stems) -> genre to stems.split(' ') }

private val marks = Regex("""\p{M}+""")
private val separators = Regex("""[^\p{L}\p{N}]+""")
private val nonfiction = Regex("""\bnon fiction\b""")

private fun words(subject: String) = Normalizer.normalize(subject.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
    .replace(marks, "").replace(separators, " ").replace(nonfiction, "nonfiction").split(' ')

/** "Roman policier" and "Romance" are fiction. "Roman law", "Romans -- History" and "Romania" are not. */
private fun isNovel(subject: List<String>) =
    subject.any { it.startsWith("roman") && !it.startsWith("romania") } &&
        "empire" !in subject && "law" !in subject && !("romans" in subject && "history" in subject)

private fun genreOf(subjects: List<String>): TasteGenre {
    val each = subjects.map(::words)
    val tokens = each.flatten()
    return genrePrefixes.firstOrNull { (genre, prefixes) ->
        tokens.any { token -> prefixes.any { token.startsWith(it) } } ||
            genre == TasteGenre.FICTION && each.any(::isNovel)
    }?.first ?: TasteGenre.OTHER
}

private class BookProfile(val book: TasteBook) {
    val genre = genreOf(book.subjects)
    val reference = genre == TasteGenre.REFERENCE || genre == TasteGenre.MANUAL

    // A broad comparison group when the metadata supplies no direct reading level.
    val difficulty = book.difficulty?.takeIf { it.isNotBlank() } ?: when (genre) {
        TasteGenre.REFERENCE, TasteGenre.MANUAL, TasteGenre.SCIENCE, TasteGenre.PHILOSOPHY -> "advanced"
        TasteGenre.FICTION -> "light"
        TasteGenre.OTHER -> null
        else -> "standard"
    }
    val groups = buildList {
        if (genre != TasteGenre.OTHER) add("genre:$genre" to 4)
        book.language?.substringBefore('-')?.substringBefore('_')?.lowercase()?.takeIf { it.isNotBlank() }?.let {
            add("language:$it" to 3)
        }
        if (difficulty != null) add("difficulty:$difficulty" to 2)
        book.words?.takeIf { it > 0 }?.let {
            add("length:" + when {
                it < 30_000 -> "short"
                it < 100_000 -> "medium"
                else -> "long"
            } to 1)
        }
    }
}

private fun TasteSession.localDay(): Long =
    Math.floorDiv(startedAt + utcOffsetSeconds * 1000L, 86_400_000L)

/** Prefix sums on days with any reading. A holiday with no reading never becomes a long absence. */
private class ActiveCalendar(sessions: List<TasteSession>) {
    private val byDay = sessions.groupingBy { it.localDay() }.fold(0L) { total, s -> total + s.activeSeconds }.toSortedMap()
    private val index = byDay.keys.withIndex().associate { it.value to it.index }
    private val totals = byDay.values.runningFold(0L) { total, value -> total + value }
    fun index(session: TasteSession) = index.getValue(session.localDay())
    fun seconds(first: Int, last: Int) = totals[last + 1] - totals[first]
}

private enum class Signal(val weight: Int) {
    RETURNS(25), CHOICE(20), DURATION(15), CONTINUITY(15), COMPLETION(10), PACE(5), NOTES(5), REREADING(5),
}

private data class Evidence(
    val signals: Map<Signal, Double?>,
    val days: Int,
    val seconds: Long,
)

private fun BookProfile.evidence(sessions: List<TasteSession>, calendar: ActiveCalendar): Evidence? {
    val seconds = sessions.sumOf { it.activeSeconds }
    if (seconds < 600 || (sessions.size < 2 && !book.finished)) return null
    val days = sessions.mapTo(mutableSetOf(), calendar::index)
    val first = days.min()
    val last = days.max()
    var progress = 0.0
    var timedWords = 0.0
    var timedSeconds = 0L
    for (session in sessions) {
        val delta = session.progressionRead?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
        progress += delta
        val words = session.wordsRead?.toDouble() ?: (book.words ?: 0L) * delta
        if (words > 0) {
            timedWords += words
            timedSeconds += session.activeSeconds
        }
    }
    val pace = if (timedSeconds > 0) (timedWords * 60 / timedSeconds).takeIf { it in 30.0..900.0 } else null
    val completion = when {
        book.finished -> 1.0
        book.abandoned -> -0.25
        else -> 0.0
    }
    val singleDayFinish = book.finished && first == last
    val available = calendar.seconds(first, last)
    val signals = mapOf(
        Signal.RETURNS to if (reference || singleDayFinish) null else ((days.size - 1) / 4.0).coerceAtMost(1.0),
        Signal.CHOICE to if (reference || (singleDayFinish && seconds == available)) null else seconds.toDouble() / available,
        Signal.DURATION to (seconds.toDouble() / sessions.size).coerceAtMost(3600.0),
        Signal.CONTINUITY to if (reference || first == last) null else (days.size - 1.0) / (last - first),
        Signal.COMPLETION to if (reference) null else completion,
        Signal.PACE to if (reference) null else pace,
        Signal.NOTES to (book.notes * 3600.0 / seconds).coerceIn(0.0, 12.0),
        // Only a cumulative traversal beyond the whole book counts. A seek alone is not a reread.
        Signal.REREADING to ((progress - 1) * 3).coerceIn(0.0, 1.0),
    )
    return Evidence(signals, days.size, seconds)
}

private class Group {
    var size = 0
    val sums = DoubleArray(Signal.entries.size)
    val counts = IntArray(Signal.entries.size)

    fun add(row: Evidence) {
        size++
        row.signals.forEach { (signal, value) ->
            if (value != null) {
                sums[signal.ordinal] += value
                counts[signal.ordinal]++
            }
        }
    }
}

private data class Score(
    val genre: TasteGenre,
    val features: DoubleArray,
    val confidence: Int,
) {
    val base = 50 + Signal.entries.sumOf { features[it.ordinal] * it.weight } / 2
    // Attention is observable even when the reader disliked a book they worked through.
    val engagement = 50 + Signal.entries.take(4).sumOf { features[it.ordinal] * it.weight } / 1.5

    fun reasons(profile: BookProfile, calibrated: Boolean) = buildList {
        fun value(signal: Signal) = features[signal.ordinal]
        if (profile.reference) add(TasteReason.REFERENCE)
        if (value(Signal.RETURNS) >= 0.25) add(TasteReason.RETURNS)
        if (value(Signal.CHOICE) >= 0.25) add(TasteReason.PREFERRED)
        if (value(Signal.CHOICE) <= -0.25) add(TasteReason.LESS_CHOSEN)
        if (value(Signal.DURATION) >= 0.25) add(TasteReason.LONG_SESSIONS)
        if (value(Signal.DURATION) <= -0.25) add(TasteReason.SHORT_SESSIONS)
        if (value(Signal.CONTINUITY) >= 0.25) add(TasteReason.CONTINUITY)
        if (value(Signal.CONTINUITY) <= -0.25) add(TasteReason.INTERRUPTED)
        if (value(Signal.COMPLETION) > 0) add(TasteReason.FINISHED)
        if (value(Signal.COMPLETION) < 0) add(TasteReason.ABANDONED)
        if (value(Signal.PACE) >= 0.25) add(TasteReason.PACE)
        if (value(Signal.NOTES) >= 0.25) add(TasteReason.NOTES)
        if (value(Signal.REREADING) >= 0.25) add(TasteReason.REREADING)
        if (calibrated) add(TasteReason.CALIBRATED)
    }
}

private fun BookProfile.score(row: Evidence, groups: Map<String, Group>, all: Group): Score {
    val peers = this.groups.map { (name, weight) -> groups.getValue(name) to weight }
    // A book matching on several axes contributes on each. Exclude the target from every axis.
    fun compare(signal: Signal, fallback: Double?, scale: Double? = null): Double {
        val own = row.signals[signal] ?: return 0.0
        val i = signal.ordinal
        val count = peers.sumOf { (group, weight) -> (group.counts[i] - 1) * weight }
        val mean = when {
            count > 0 -> peers.sumOf { (group, weight) -> (group.sums[i] - own) * weight } / count
            all.counts[i] > 1 -> (all.sums[i] - own) / (all.counts[i] - 1)
            else -> fallback ?: return 0.0
        }
        return ((own - mean) / (scale ?: maxOf(50.0, mean * 0.5))).coerceIn(-1.0, 1.0)
    }
    val features = DoubleArray(Signal.entries.size) { i ->
        when (val signal = Signal.entries[i]) {
            Signal.RETURNS, Signal.CHOICE, Signal.CONTINUITY -> compare(signal, 0.5, 0.5)
            Signal.DURATION -> compare(signal, 1200.0, 1200.0)
            Signal.COMPLETION, Signal.REREADING -> row.signals[signal] ?: 0.0
            Signal.PACE -> compare(signal, null).coerceAtLeast(0.0)
            Signal.NOTES -> compare(signal, 0.0, 4.0).coerceAtLeast(0.0)
        }
    }
    val count = (peers.maxOfOrNull { it.first.size } ?: 1) - 1
    val confidence = 20 + minOf(35, row.days * 7) + minOf(25L, row.seconds / 360).toInt() + minOf(15, count * 3)
    return Score(genre, features, confidence)
}

/** Ridge-shrunk residuals. Sufficient statistics let every prediction leave out its own rating. */
private class Calibration {
    var count = 0
    var sum = 0.0
    private val x = DoubleArray(Signal.entries.size)
    private val xx = DoubleArray(x.size)
    private val xy = DoubleArray(x.size)
    private val genreCounts = IntArray(TasteGenre.entries.size)
    private val genreSums = DoubleArray(genreCounts.size)

    fun include(score: Score, residual: Double, sign: Int) {
        count += sign
        sum += residual * sign
        genreCounts[score.genre.ordinal] += sign
        genreSums[score.genre.ordinal] += residual * sign
        score.features.forEachIndexed { i, value ->
            x[i] += value * sign
            xx[i] += value * value * sign
            xy[i] += value * residual * sign
        }
    }

    fun adjust(score: Score): Double {
        if (count < 6) return score.base
        val bias = sum / (count + 6)
        if (count < 20) return score.base + bias
        // Independent, strongly regularized slopes keep correlated behavior from dominating.
        val personal = x.indices.sumOf { i ->
            score.features[i] * (xy[i] - x[i] * bias) / (xx[i] + 20)
        }.coerceIn(-20.0, 20.0)
        val g = score.genre.ordinal
        val genre = if (count >= 50 && score.genre != TasteGenre.OTHER && genreCounts[g] >= 5) {
            (genreSums[g] - genreCounts[g] * bias) / (genreCounts[g] + 10)
        } else 0.0
        return score.base + bias + personal + genre
    }
}

private fun Double.points(): Int = roundToInt().coerceIn(0, 100)

/** Ratings are one to five stars. Explicit ratings remain independent of inferred scores. */
internal fun estimateTaste(
    books: List<TasteBook>,
    sessions: List<TasteSession>,
    ratings: Map<String, Int>,
): Map<String, TasteEstimate> {
    val profiles = books.associate { it.bookKey to BookProfile(it) }
    val active = sessions.filter { session ->
        val profile = profiles[session.bookKey]
        val delta = session.progressionRead
        session.activeSeconds >= 60 && (
            delta == null || (delta.isFinite() && delta > 0) || (session.wordsRead ?: 0) > 0 ||
                profile?.reference == true || (profile?.book?.notes ?: 0) > 0
            )
    }
    val calendar = ActiveCalendar(active)
    val byBook = active.groupBy { it.bookKey }
    val all = Group()
    val groups = mutableMapOf<String, Group>()
    val evidence = mutableMapOf<String, Evidence>()
    profiles.forEach { (key, profile) ->
        val row = profile.evidence(byBook[key].orEmpty(), calendar) ?: return@forEach
        evidence[key] = row
        all.add(row)
        profile.groups.forEach { (group, _) -> groups.getOrPut(group) { Group() }.add(row) }
    }
    val scores = evidence.mapValues { (key, row) -> profiles.getValue(key).score(row, groups, all) }
    val training = Calibration()
    val residuals = mutableMapOf<String, Double>()
    scores.forEach { (key, score) ->
        val rating = ratings[key]?.takeIf { it in 1..5 } ?: return@forEach
        val residual = (rating - 1) * 25 - score.base
        training.include(score, residual, 1)
        residuals[key] = residual
    }
    return profiles.mapValues { (key, profile) ->
        val score = scores[key] ?: return@mapValues TasteEstimate(
            null, null, 0, listOf(TasteReason.INSUFFICIENT), training.count, profile.genre, profile.difficulty, profile.book.language,
        )
        val residual = residuals[key]
        if (residual != null) training.include(score, residual, -1)
        val result = TasteEstimate(
            score.engagement.points(), training.adjust(score).points(), score.confidence,
            score.reasons(profile, training.count >= 6), training.count, profile.genre, profile.difficulty, profile.book.language,
        )
        if (residual != null) training.include(score, residual, 1)
        result
    }
}
