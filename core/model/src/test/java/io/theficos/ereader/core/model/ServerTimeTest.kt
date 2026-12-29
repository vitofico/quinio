package io.theficos.ereader.core.model

import com.google.common.truth.Truth.assertThat
import java.time.Instant
import org.junit.Test

class ServerTimeTest {
    @Test fun `server times are read with an offset or Z`() {
        val expected = Instant.ofEpochSecond(1_767_261_600, 123_456_000)
        assertThat(parseServerTime("2026-01-01T10:00:00.123456+00:00")).isEqualTo(expected)
        assertThat(parseServerTime("2026-01-01T12:00:00.123456+02:00")).isEqualTo(expected)
        assertThat(parseServerTime("2026-01-01T10:00:00.123456Z")).isEqualTo(expected)
    }
}
