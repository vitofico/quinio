package io.theficos.ereader.queue

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StoreSearchTest {
    @Test fun onlyTitleAndAuthorLeaveQueue() {
        val edition = QueueEdition("id", "Home", "Title", "Author", "https://private.example", catalogKey = "key")
        val item = QueueItem("  Il\n  libro ", " E. Rossi ", edition = edition, rationale = "Private")
        assertThat(storeQuery(item)).isEqualTo("Il libro E. Rossi")
        assertThat(storeQuery(item.copy(author = null))).isEqualTo("Il libro")
    }

    @Test fun ranksByBookLanguageAndPreservesAllChoices() {
        mapOf("it-IT" to BookStore.UNILIBRO, "spa" to BookStore.CASA, "FR" to BookStore.EPAGINE,
            "de_AT" to BookStore.THALIA, "en" to BookStore.EBOOKS, "" to BookStore.EBOOKS
        ).forEach { (lang, first) ->
            val options = storesFor(lang)
            assertThat(options.take(3)).containsExactly(first, BookStore.KOBO, BookStore.AMAZON).inOrder()
            assertThat(options).containsExactlyElementsIn(BookStore.entries)
        }
        assertThat(storeCountry("gb")).isEqualTo("GB")
        assertThat(storeCountry("unknown")).isEqualTo("US")
    }
}
