package io.theficos.ereader.ui.stats

import io.theficos.ereader.data.local.db.BookProgressRow
import io.theficos.ereader.data.local.db.ReadingSessionEntity
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong

enum class ReadingRange {
    WEEK, MONTH, YEAR, ALL;

    fun start(today: LocalDate): LocalDate? = when (this) {
        WEEK -> today.minusDays(6)
        MONTH -> today.minusDays(29)
        YEAR -> today.withDayOfMonth(1).minusMonths(11)
        ALL -> null
    }
}

/** Clip on the recorded local day, including only the in-period share of a midnight crossing. */
internal fun periodStats(
    all: ReadingStats,
    range: ReadingRange,
    sessions: List<ReadingSessionEntity>,
    progress: List<BookProgressRow>,
    words: Map<String, Long>,
    now: Long,
    zone: ZoneId,
    firstDay: DayOfWeek,
): ReadingStats {
    val start = range.start(all.today) ?: return all
    val rows = sessions.mapNotNull { session ->
        val offset = session.utcOffsetSeconds * 1_000L
        val from = start.toEpochDay() * 86_400_000L - offset
        val until = (all.today.toEpochDay() + 1) * 86_400_000L - offset
        val end = session.startedAt + session.activeSeconds * 1_000
        if (session.activeSeconds <= 0 || end <= from || session.startedAt >= until) return@mapNotNull null
        if (session.startedAt >= from && end <= until) return@mapNotNull session
        val clippedStart = maxOf(session.startedAt, from)
        val clippedEnd = minOf(end, until)
        val seconds = clippedEnd.floorDiv(1_000L) - clippedStart.floorDiv(1_000L)
        if (seconds <= 0) return@mapNotNull null
        val fraction = seconds.toDouble() / session.activeSeconds
        session.copy(
            startedAt = clippedStart,
            endedAt = clippedEnd,
            activeSeconds = seconds,
            wordsRead = session.wordsRead?.let { (it * fraction).roundToLong() },
            progressionRead = session.progressionRead * fraction,
        )
    }
    val result = readingStats(rows, progress, words, now, zone, firstDay)
    val finished = progress.count { row ->
        row.finishedAt?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() in start..all.today } == true
    }
    // Remaining time is a property of the book, based on the reader's entire history with it.
    val remaining = all.books.associate { it.bookKey to it.secondsLeft }
    return result.copy(
        // Streaks describe the reader's history and may span the selected window.
        currentStreak = all.currentStreak,
        longestStreak = all.longestStreak,
        booksFinished = finished,
        books = result.books.map { it.copy(secondsLeft = remaining[it.bookKey]) },
        weeklySpeed = result.weeklySpeed.filter { it.weekStart.plusDays(6) >= start },
    )
}

internal enum class BarUnit { DAY, MONTH, YEAR }

internal data class ReadingChart(
    val unit: BarUnit,
    val bars: List<Pair<LocalDate, Long>>,
    val averageSeconds: Long,
    val activeDays: Int,
)

internal fun ReadingStats.chart(range: ReadingRange): ReadingChart {
    val start = range.start(today) ?: minOf(daily.keys.minOrNull() ?: today, today)
    val end = if (range == ReadingRange.ALL) maxOf(today, daily.keys.maxOrNull() ?: today) else today
    val days = ChronoUnit.DAYS.between(start, end) + 1
    val months = ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(end)) + 1
    val unit = when {
        days <= 30 -> BarUnit.DAY
        months <= 24 -> BarUnit.MONTH
        else -> BarUnit.YEAR
    }
    val yearStep = (end.year - start.year + 24) / 24
    fun bucket(day: LocalDate) = when (unit) {
        BarUnit.DAY -> day
        BarUnit.MONTH -> day.withDayOfMonth(1)
        BarUnit.YEAR -> LocalDate.of(day.year - (day.year - start.year) % yearStep, 1, 1)
    }
    val activity = daily.filter { (day, time) -> day in start..end && time > 0 }
    val totals = activity.entries.groupingBy { bucket(it.key) }.fold(0L) { total, entry -> total + entry.value }
    val first = bucket(start)
    val last = bucket(end)
    // Keep an all-time series bounded even for a sparse history spanning distant years.
    val bars = when (unit) {
        BarUnit.DAY -> List(days.toInt()) { first.plusDays(it.toLong()) }
        BarUnit.MONTH -> List(months.toInt()) { first.plusMonths(it.toLong()) }
        BarUnit.YEAR -> (first.year..last.year step yearStep).map { LocalDate.of(it, 1, 1) }
    }
    val values = bars.map { it to (totals[it] ?: 0L) }
    return ReadingChart(unit, values, (activity.values.sum().toDouble() / days).roundToLong(), activity.size)
}
