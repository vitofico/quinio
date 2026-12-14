package io.theficos.ereader.ui.stats

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.local.db.BookProgressRow
import io.theficos.ereader.data.local.db.ReadingSessionEntity
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Test

class ReadingPeriodTest {
    private val today = LocalDate.of(2026, 12, 14)
    private val zone = ZoneOffset.UTC
    private val firstDay = DayOfWeek.MONDAY
    private val now = today.atTime(22, 0).toInstant(zone).toEpochMilli()

    private fun session(day: LocalDate, key: String, seconds: Long = 600L, hour: Int = 9, offset: Int = 0): ReadingSessionEntity {
        val start = day.atTime(hour, 0).toInstant(ZoneOffset.ofHours(offset)).toEpochMilli()
        return ReadingSessionEntity(
            bookKey = key, title = key, author = null, startedAt = start, endedAt = start + seconds * 1000,
            utcOffsetSeconds = offset * 3600, activeSeconds = seconds, progressionRead = 0.1, wordsRead = seconds * 2,
        )
    }

    private fun period(
        range: ReadingRange, rows: List<ReadingSessionEntity>, progress: List<BookProgressRow> = emptyList(),
    ): ReadingStats {
        val all = readingStats(rows, progress, emptyMap(), now, zone, firstDay)
        return periodStats(all, range, rows, progress, emptyMap(), now, zone, firstDay)
    }

    @Test fun rollingPeriodsUseCalendarDaysIncludingDaysWithoutReading() {
        val rows = listOf(
            session(today, "A", 600), session(today, "A", 120),
            session(today.minusDays(6), "B", 540), session(today.minusDays(7), "C", 540),
            session(today.minusDays(29), "D", 1200), session(today.minusDays(30), "E"),
        )
        val week = period(ReadingRange.WEEK, rows)
        val chart = week.chart(ReadingRange.WEEK)
        assertThat(chart.bars).hasSize(7)
        assertThat(chart.activeDays).isEqualTo(2)
        assertThat(chart.averageSeconds).isEqualTo(180L)
        assertThat(chart.bars.sumOf { it.second }).isEqualTo(week.totalSeconds)
        assertThat(week.books.map { it.bookKey }).containsExactly("A", "B")
        val month = period(ReadingRange.MONTH, rows).chart(ReadingRange.MONTH)
        assertThat(month.bars).hasSize(30)
        assertThat(month.activeDays).isEqualTo(4)
        assertThat(month.averageSeconds).isEqualTo(100L)
    }

    @Test fun midnightBoundaryUsesRecordedOffsetForHoursBookTotalsAndPace() {
        val rows = listOf(session(today.minusDays(7), "X", seconds = 4200, hour = 23, offset = 8))
        val stats = period(ReadingRange.WEEK, rows)
        assertThat(stats.totalSeconds).isEqualTo(600L)
        assertThat(stats.books.single().seconds).isEqualTo(600L)
        assertThat(stats.wordsPerMinute).isEqualTo(120.0)
        assertThat(stats.byHour[0]).isEqualTo(600L)
        assertThat(stats.byHour[23]).isEqualTo(0L)
        assertThat(stats.byWeekday.sum()).isEqualTo(stats.totalSeconds)
    }

    @Test fun yearGroupsTwelveCalendarMonthsAndCountsFinishesInRange() {
        val jan = session(LocalDate.of(2026, 1, 1), "jan")
        val dec = session(LocalDate.of(2025, 12, 31), "dec")
        val progress = listOf(jan, dec).map { BookProgressRow(it.bookKey, 1.0, it.endedAt, null) }
        val year = period(ReadingRange.YEAR, listOf(jan, dec), progress)
        assertThat(year.booksFinished).isEqualTo(1)
        val chart = year.chart(ReadingRange.YEAR)
        assertThat(chart.bars).hasSize(12)
        assertThat(chart.bars.first()).isEqualTo(LocalDate.of(2026, 1, 1) to 600L)
        assertThat(chart.activeDays).isEqualTo(1)
        assertThat(chart.unit).isEqualTo(BarUnit.MONTH)
    }

    @Test fun emptyRecentPeriodLeavesAllTimeAvailableAndPreservesPreviousActivity() {
        val rows = listOf(session(today.minusDays(31), "earlier"))
        val week = period(ReadingRange.WEEK, rows)
        assertThat(week.isEmpty).isTrue()
        assertThat(week.chart(ReadingRange.WEEK).averageSeconds).isEqualTo(0L)
        val all = period(ReadingRange.ALL, rows)
        val chart = all.chart(ReadingRange.ALL)
        assertThat(chart.averageSeconds).isEqualTo(19L)
        assertThat(chart.activeDays).isEqualTo(1)
        assertThat(chart.bars.sumOf { it.second }).isEqualTo(all.totalSeconds)
    }

    @Test fun sparseHistoryBoundsNumberOfBarsWithoutDroppingReadTime() {
        val all = period(ReadingRange.ALL, listOf(session(today.minusYears(50), "a"), session(today, "b")))
        val chart = all.chart(ReadingRange.ALL)
        assertThat(chart.unit).isEqualTo(BarUnit.YEAR)
        assertThat(chart.bars.size).isAtMost(24)
        assertThat(chart.bars.sumOf { it.second }).isEqualTo(1200L)
        assertThat(chart.activeDays).isEqualTo(2)
    }

    @Test fun weeklyChartDoesNotShortenTheCurrentOrLongestStreak() {
        val rows = (0L until 40L).map { session(today.minusDays(it), "reading") }
        val stats = period(ReadingRange.WEEK, rows)
        assertThat(stats.chart(ReadingRange.WEEK).activeDays).isEqualTo(7)
        assertThat(stats.currentStreak).isEqualTo(40)
        assertThat(stats.longestStreak).isEqualTo(40)
    }
}
