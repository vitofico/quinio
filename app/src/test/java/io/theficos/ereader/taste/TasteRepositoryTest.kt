package io.theficos.ereader.taste

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import org.junit.Test

class TasteRepositoryTest {
    private val docs = listOf("source", "author", "theme", "unrelated", "finished", "started", "duplicate")
        .mapIndexed { i, key ->
            key to Document(
                i.toLong(), DocumentIdentity(contentHash = key), if (key == "duplicate") "source" else key,
                if (key in listOf("theme", "unrelated")) "Other" else "Writer", "", "", null, 0,
            )
        }.toMap()
    private val books = docs.keys.map { key ->
        TasteBook(key, subjects = if (key == "unrelated") emptyList() else listOf("Politics"), finished = key == "finished")
    }

    @Test fun weakEvidenceNeverTurnsIntoASuggestionAndManualRatingsWin() {
        val base = estimateTaste(books, emptyList(), emptyMap()).getValue("source")
        fun picks(rating: Int?, score: Int, confidence: Int) = tastePicks(
            docs, books, mapOf("source" to base.copy(appreciation = score, confidence = confidence)),
            if (rating != null) mapOf("source" to rating) else emptyMap(), setOf("source", "started"),
        )
        assertThat(picks(null, 95, 10)).isEmpty()
        assertThat(picks(2, 95, 90)).isEmpty()
        val explicit = picks(5, 25, 10)
        assertThat(explicit.map { it.book.title }).containsExactly("author", "theme").inOrder()
        assertThat(explicit.map { it.sameAuthor }).containsExactly(true, false).inOrder()
        assertThat(explicit).isEqualTo(picks(null, 90, 75))
        assertThat(explicit.map { it.basedOn.title }.distinct()).containsExactly("source")
    }

    @Test fun sampleNeedsEnoughTextAndPunctuation() {
        assertThat(sampledDifficulty("A short blurb.")).isNull()
        assertThat(sampledDifficulty("chapter ".repeat(200))).isNull()
        assertThat(sampledDifficulty("Una casa nel sole. ".repeat(60))).isEqualTo("light")
        assertThat(sampledDifficulty(("matematica ".repeat(30) + ". ").repeat(6))).isEqualTo("advanced")
        assertThat(sampledDifficulty((("un ".repeat(15) + "argomento ".repeat(3)) + ". ").repeat(10))).isEqualTo("standard")
    }
}
