package io.theficos.ereader.taste

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.*
import org.junit.Test

class TasteContractTest {
    @Test fun matchesWebAcrossLearningThresholds() {
        val cases = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/taste.v1.json")).readText()).jsonObject
        fun JsonElement.ints() = jsonArray.map { it.jsonPrimitive.int }
        val books = List(74) { i ->
            TasteBook(i.toString(), listOf(if (i % 2 == 1) "Fiction" else "Philosophy"),
                if (i % 3 != 0) "it" else "fr", 32000L, finished = i % 3 == 0, notes = i % 7)
        }
        val sessions = books.flatMapIndexed { i, book ->
            List(2 + i % 5) { j ->
                TasteSession(book.bookKey, (2 * i + j) * 86400000L, 0, 600L + 100 * (i % 13), 0.1)
            }
        }
        for ((n, expected) in cases.getValue("appreciationByVotes").jsonObject) {
            val votes = (1..n.toInt()).associate { it.toString() to if (it % 2 == 0) 5 else 3 }
            val scores = estimateTaste(books, sessions, votes)
            val targets = cases.getValue("targets").ints().map { scores.getValue(it.toString()) }
            assertThat(targets.map { it.engagement }).isEqualTo(cases.getValue("engagement").ints())
            assertThat(targets.map { it.confidence }).isEqualTo(cases.getValue("confidence").ints())
            assertThat(targets.map { it.appreciation }).isEqualTo(expected.ints())
        }
    }
}
