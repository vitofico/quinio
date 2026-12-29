package io.theficos.ereader.ui

import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ServerTimeTextTest {
    private val now = Instant.parse("2026-11-15T20:00:00Z")

    @Test fun `a past moment reads as time ago`() {
        assertThat(relativeFromNow(now.minusSeconds(180), now)).isEqualTo("3 minutes ago")
    }

    @Test fun `a server stamp slightly ahead of this device's clock still reads as just now`() {
        assertThat(relativeFromNow(now.plusSeconds(2), now)).isEqualTo(relativeFromNow(now, now))
    }

    @Test fun `a server time reads in the reader's own zone and format`() {
        val stamp = "2026-12-30T00:00:00+00:00"
        fun shown(zone: String, locale: Locale) =
            // Some Android versions put a narrow no-break space before PM.
            localServerTime(stamp, ZoneId.of(zone), locale).replace('\u202f', ' ')
        assertThat(shown("America/New_York", Locale.US)).isEqualTo("Dec 29, 2026, 7:00 PM")
        assertThat(shown("Europe/Rome", Locale.GERMANY)).isEqualTo("30.12.2026, 01:00")
        assertThat(localServerTime("soon")).isEqualTo("soon")
        assertThat(relativeServerTime("soon")).isNull()
    }
}
