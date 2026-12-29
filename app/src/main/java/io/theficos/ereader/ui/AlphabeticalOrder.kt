package io.theficos.ereader.ui

import android.icu.text.CollationKey
import android.icu.text.Collator
import java.util.Locale

/**
 * Sorted by the first of [texts], then by the next, in the alphabet of the reader's language: É
 * beside E, and opening quotes or brackets ignored. Items without the text come last.
 */
internal fun <T> List<T>.alphabetical(vararg texts: (T) -> String?, locale: Locale = Locale.getDefault()): List<T> {
    val collator = Collator.getInstance(locale)
    // One key per item: comparing through the collator would parse both texts at every step of the sort.
    val keyed = map { item ->
        item to texts.map { text ->
            text(item)?.takeIf(String::isNotBlank)?.let { value ->
                collator.getCollationKey(value.dropWhile { !it.isLetterOrDigit() }.ifEmpty { value })
            }
        }
    }
    val order = texts.indices
        .map { i -> compareBy<Pair<T, List<CollationKey?>>, CollationKey?>(nullsLast()) { it.second[i] } }
        .reduce { first, next -> first.then(next) }
    return keyed.sortedWith(order).map { it.first }
}
