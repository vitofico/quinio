package io.theficos.ereader.taste

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TasteEngineTest {
    private val book = TasteBook("a", listOf("Romanzo storico"), "it-IT", words = 50_000)

    private fun sessions(key: String, vararg days: Int) = days.map {
        TasteSession(key, it * 86_400_000L, 0, 1200, 0.1)
    }

    private fun estimate(target: TasteBook, rows: List<TasteSession>) =
        estimateTaste(listOf(target), rows, emptyMap()).getValue(target.bookKey)

    @Test fun noReadingOrOnlyPreviewsPreserveMetadataWithoutInventingAppreciation() {
        val missing = estimate(book, emptyList())
        assertThat(missing.genre).isEqualTo(TasteGenre.FICTION)
        assertThat(missing.difficulty).isEqualTo("light")
        assertThat(missing.language).isEqualTo("it-IT")
        assertThat(missing.engagement).isNull()
        assertThat(missing.appreciation).isNull()
        assertThat(missing.confidence).isEqualTo(0)
        assertThat(missing.reasons).containsExactly(TasteReason.INSUFFICIENT)
        val previews = sessions("a", 1, 2, 3).map { it.copy(activeSeconds = 59) }
        assertThat(estimate(book, previews + sessions("a", 10))).isEqualTo(missing)
        assertThat(estimate(book.copy(finished = true), previews)).isEqualTo(missing)
    }

    @Test fun idleOpeningsAreDifferentFromSyncedTimeWithoutProgressData() {
        val idle = sessions("a", 1, 2, 3).map { it.copy(progressionRead = 0.0) }
        assertThat(estimate(book, idle).engagement).isNull()
        val remote = idle.map { it.copy(progressionRead = null) }
        assertThat(estimate(book, remote).engagement).isNotNull()
    }

    @Test fun singleSittingFinishNeedsNoReturnAndCompletionDoesNotChangeAttention() {
        val once = estimate(book.copy(finished = true), sessions("a", 1))
        assertThat(once.engagement).isEqualTo(50)
        assertThat(once.appreciation).isEqualTo(55)
        assertThat(once.reasons).containsExactly(TasteReason.FINISHED)
        val rows = sessions("a", 1, 2, 3)
        val inProgress = estimate(book, rows)
        val annotated = estimate(book.copy(finished = true, notes = 10), rows)
        assertThat(annotated.engagement).isEqualTo(inProgress.engagement)
        assertThat(annotated.appreciation!!).isGreaterThan(inProgress.appreciation!!)
    }

    @Test fun holidaysPreserveContinuityButReadingOtherTitlesChangesIt() {
        val target = book.copy(finished = true)
        val regular = estimate(target, sessions("a", 1, 2, 3))
        assertThat(regular.engagement).isEqualTo(73)
        assertThat(regular.appreciation).isEqualTo(73)
        assertThat(regular.confidence).isEqualTo(51)
        assertThat(regular.reasons).containsExactly(TasteReason.PREFERRED, TasteReason.CONTINUITY, TasteReason.FINISHED)
        val holiday = sessions("a", 1, 90, 250)
        assertThat(estimate(target, holiday.reversed())).isEqualTo(regular)
        val interrupted = estimate(target, holiday + sessions("other", 2, 3, 4, 5, 6, 7))
        assertThat(interrupted.reasons).containsAtLeast(TasteReason.INTERRUPTED, TasteReason.LESS_CHOSEN)
        assertThat(interrupted.appreciation!!).isLessThan(regular.appreciation!!)
    }

    @Test fun localDaysUseRecordedOffsetAndIgnoreClockOrder() {
        val days = sessions("a", 1, 2, 3)
        val shifted = days.map { it.copy(startedAt = it.startedAt - 60_000, utcOffsetSeconds = 3600) }
        assertThat(estimate(book, listOf(days[0], shifted[1], days[2]))).isEqualTo(estimate(book, days))
    }

    @Test fun abandonmentIsWeakAndConsultingAManualDoesNotRequireCompletion() {
        val rows = sessions("a", 1, 2, 3, 4, 5)
        val abandoned = estimate(book.copy(abandoned = true), rows)
        assertThat(abandoned.engagement).isEqualTo(estimate(book, rows).engagement)
        assertThat(abandoned.appreciation!!).isGreaterThan(50)
        assertThat(abandoned.reasons).contains(TasteReason.ABANDONED)
        val manual = book.copy(subjects = listOf("Manuale di matematica"))
        val lookup = estimate(manual.copy(abandoned = true), rows)
        assertThat(lookup).isEqualTo(estimate(manual.copy(finished = true), rows))
        assertThat(lookup.reasons).containsExactly(TasteReason.REFERENCE)
    }

    @Test fun closerPeersSetTheDurationBaselineAndMissingMetadataFallsBackToPersonalHistory() {
        val similar = book.copy(bookKey = "b")
        val unlike = TasteBook("c", listOf("Science"), "de", 125_000)
        val rows = sessions("a", 1, 2) + sessions("b", 3, 4).map { it.copy(activeSeconds = 600) } +
            sessions("c", 5, 6).map { it.copy(activeSeconds = 2400) }
        val scored = estimateTaste(listOf(book, similar, unlike), rows, emptyMap())
        assertThat(scored.getValue("a").reasons).contains(TasteReason.LONG_SESSIONS)
        val fallback = estimateTaste(listOf(TasteBook("a"), similar, unlike), rows, emptyMap())
        assertThat(fallback.getValue("a").reasons).contains(TasteReason.SHORT_SESSIONS)
    }

    @Test fun relativePaceNotesAndRereadingUseEvidenceNotTheCurrentPosition() {
        val rows = sessions("a", 1, 2, 3).map { it.copy(progressionRead = 0.45, wordsRead = 6_000) } +
            sessions("b", 4, 5, 6).map { it.copy(wordsRead = 3_000) }
        val scores = estimateTaste(listOf(book.copy(notes = 5), book.copy(bookKey = "b", progress = 1.0)), rows, emptyMap())
        assertThat(scores.getValue("a").reasons).containsAtLeast(TasteReason.PACE, TasteReason.NOTES, TasteReason.REREADING)
        assertThat(scores.getValue("b").reasons).containsNoneOf(TasteReason.PACE, TasteReason.NOTES, TasteReason.REREADING)
    }

    private fun trained(count: Int, stars: (Int) -> Int): TasteEstimate {
        val labels = (1..count).associate { it.toString() to stars(it) }
        val examples = (1..count).map {
            book.copy(bookKey = it.toString(), subjects = listOf(if (it % 2 == 0) "Science" else "Fiction"))
        }
        val books = examples + book
        val rows = books.flatMap { sessions(it.bookKey, 1, 2, 3) }
        return estimateTaste(books, rows, labels).getValue("a")
    }

    @Test fun biasBeginsAtSixAndGenreAdjustmentAtFifty() {
        assertThat(trained(5) { 5 }.appreciation).isEqualTo(50)
        val six = trained(6) { 5 }
        assertThat(six.appreciation).isEqualTo(75)
        assertThat(six.engagement).isEqualTo(50)
        assertThat(six.reasons).contains(TasteReason.CALIBRATED)
        val oddHigh: (Int) -> Int = { if (it % 2 == 1) 5 else 1 }
        assertThat(trained(49, oddHigh).appreciation).isEqualTo(51)
        assertThat(trained(50, oddHigh).appreciation).isEqualTo(86)
    }

    @Test fun regularizedSlopesLearnFromOtherBooksOnly() {
        val books = (0..20).map { book.copy(bookKey = it.toString(), finished = it % 2 == 0) }
        val rows = books.flatMap { sessions(it.bookKey, 1, 2, 3) }
        val stars = (1..20).associate { it.toString() to if (it % 2 == 0) 5 else 1 }
        fun score(votes: Map<String, Int>) = estimateTaste(books, rows, votes).getValue("0")
        val target = score(stars)
        assertThat(target.calibrationCount).isEqualTo(20)
        assertThat(target.appreciation!!).isGreaterThan(score(stars - "20").appreciation!!)
        assertThat(score(stars + ("0" to 1))).isEqualTo(target)
        assertThat(score(stars + ("0" to 5))).isEqualTo(target)
        assertThat(score(stars + ("20" to 99))).isEqualTo(score(stars - "20"))
        assertThat(target.engagement).isEqualTo(score(emptyMap()).engagement)
    }
}
