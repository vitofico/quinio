package io.theficos.ereader.ui

import android.text.format.DateUtils
import io.theficos.ereader.core.model.parseServerTime
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Locale

/** A time the server sent, in the reader's own format and time zone; as sent when it can't be read. */
internal fun localServerTime(
    raw: String,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = try {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(locale).withZone(zone).format(parseServerTime(raw))
} catch (_: DateTimeParseException) {
    raw
}

/** "3 hours ago" for a time the server sent, or null when it can't be read. */
internal fun relativeServerTime(raw: String): String? = try {
    relativeFromNow(parseServerTime(raw))
} catch (_: DateTimeParseException) {
    null
}

// These are moments that already happened. The server stamps some of them, and
// its clock can run slightly ahead of this device's: unclamped, that reads as
// "In 0 minutes".
internal fun relativeFromNow(at: Instant, now: Instant = Instant.now()): String =
    DateUtils.getRelativeTimeSpanString(
        minOf(at, now).toEpochMilli(), now.toEpochMilli(), DateUtils.MINUTE_IN_MILLIS,
    ).toString()
