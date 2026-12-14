package io.theficos.ereader.queue

/** The only queue metadata shared when the reader explicitly opens a shop. */
internal fun storeQuery(item: QueueItem): String =
    listOfNotNull(item.title, item.author).joinToString(" ").replace(Regex("""[\s\p{Z}\p{Cc}]+"""), " ").trim()

internal fun storeCountry(country: String): String =
    country.uppercase().takeIf { it in setOf("IT", "ES", "FR", "DE", "US", "GB") } ?: "US"

// Language ranks shops. It must not silently change the reader's purchase region.
internal fun storesFor(language: String): List<BookStore> {
    val local = when (language.substringBefore('-').substringBefore('_').lowercase()) {
        "it", "ita" -> BookStore.UNILIBRO
        "es", "spa" -> BookStore.CASA
        "fr", "fra", "fre" -> BookStore.EPAGINE
        "de", "deu", "ger" -> BookStore.THALIA
        else -> BookStore.EBOOKS
    }
    return (listOf(local, BookStore.KOBO, BookStore.AMAZON) + BookStore.entries).distinct()
}
