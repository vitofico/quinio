package io.theficos.ereader.core.model

import java.time.Instant
import java.time.OffsetDateTime

/**
 * An ISO-8601 time as the server writes it, with `Z` or an offset such as `+00:00`. `Instant.parse`
 * takes an offset only from JDK 12 on, which Android 8 to 13 don't have, so server times must
 * come through here. Throws `DateTimeParseException` for anything else.
 */
fun parseServerTime(text: String): Instant = OffsetDateTime.parse(text).toInstant()
