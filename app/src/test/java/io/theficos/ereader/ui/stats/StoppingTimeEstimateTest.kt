package io.theficos.ereader.ui.stats

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.local.db.ReadingSessionEntity
import org.junit.Test

class StoppingTimeEstimateTest {
    private fun sample(seconds: Long = 300, fraction: Double = 0.02, words: Long? = 1000) = ReadingSessionEntity(
        bookKey = "a", title = "A", author = null, startedAt = 0, endedAt = seconds * 1000,
        utcOffsetSeconds = 0, activeSeconds = seconds, progressionRead = fraction, wordsRead = words,
    )
    @Test fun `sparse zero progress and inconsistent pace do not produce a time claim`() {
        assertThat(stoppingMinutes(List(2) { sample() }, 0.01)).isNull()
        assertThat(stoppingMinutes(List(3) { sample(fraction = 0.0) }, 0.01)).isNull()
        assertThat(stoppingMinutes(listOf(sample(), sample(), sample(seconds = 1200)), 0.01)).isNull()
        assertThat(stoppingMinutes(List(3) { sample(words = null) }, 0.01)).isNull()
        assertThat(stoppingMinutes(List(3) { sample() }, Double.NaN)).isNull()
    }
    @Test fun `sustained book-specific sessions produce a coarse range independent of script word counts`() {
        val prose = stoppingMinutes(List(3) { sample() }, 0.01)
        val mixedScript = stoppingMinutes(List(3) { sample(words = 6000) }, 0.01)
        assertThat(prose).isEqualTo(2..4)
        assertThat(mixedScript).isEqualTo(prose)
    }
}
