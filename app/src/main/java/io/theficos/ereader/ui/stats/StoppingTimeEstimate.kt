package io.theficos.ereader.ui.stats

import io.theficos.ereader.data.local.db.ReadingSessionEntity
import kotlin.math.ceil

/** A coarse local range from this edition's own sustained sessions, independent of script units. */
internal fun stoppingMinutes(sessions: List<ReadingSessionEntity>, fraction: Double): IntRange? {
    if (!fraction.isFinite() || fraction <= 0.0 || fraction > 1.0) return null
    val samples = sessions.filter { it.activeSeconds >= 120 && it.progressionRead in 0.001..0.15 && (it.wordsRead ?: 0) > 0 }
    if (samples.size < 3 || samples.sumOf { it.activeSeconds } < MIN_BOOK_PACE_SECONDS) return null
    val rates = samples.map { it.activeSeconds / it.progressionRead }.sorted()
    // Wide disagreement usually means sparse positions, illustrations or skimming. Don't guess.
    if (rates.last() / rates.first() > 3.0) return null
    val low = ceil(fraction * rates.first() * 0.75 / 60).toInt().coerceAtLeast(1)
    val high = ceil(fraction * rates.last() * 1.25 / 60).toInt().coerceAtLeast(low + 1)
    return low..high
}
