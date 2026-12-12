package io.theficos.ereader.ui.stats

import io.theficos.ereader.data.local.db.ReadingSessionEntity
import kotlin.math.ceil

/** A coarse local range from this edition's own sustained sessions, independent of script units. */
internal fun stoppingMinutes(sessions: List<ReadingSessionEntity>, fraction: Double): IntRange? {
    if (!fraction.isFinite() || fraction <= 0.0 || fraction > 1.0) return null
    val samples = sessions.filter {
        it.activeSeconds >= 120 && it.progressionRead in 0.001..0.15 && (it.wordsRead ?: 0) > 0
    }.sortedBy { it.startedAt }.takeLast(60)
    if (samples.size < 15 || samples.any { it.bookKey != samples.first().bookKey }) return null
    // Do not tune on the ten most recent observations. Predict the same fraction of
    // this particular edition per second, independent of how each script counts words.
    val speeds = samples.map { it.progressionRead / it.activeSeconds }
    val training = speeds.dropLast(10).sorted()
    val slow = training[training.lastIndex / 10]
    val fast = training[ceil(training.lastIndex * 0.9).toInt()]
    if (fast / slow > 3.0 || speeds.takeLast(10).count { it in slow..fast } < 8) return null
    val low = kotlin.math.floor(fraction / fast / 60).toInt().coerceAtLeast(1)
    val high = ceil(fraction / slow / 60).toInt().coerceAtLeast(low + 1)
    return low..high
}
