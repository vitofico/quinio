package io.theficos.ereader.core.metadata

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MetadataBundleTest {
    @Test fun `a book with more than the server takes is cut to its limits`() {
        val long = "x".repeat(10_000)
        val sent = MetadataBundle(
            title = " $long ", author = long, language = long, isbn = long, publisher = long, publishDate = long,
            subjects = listOf("  ", "y".repeat(200)) + List(120) { " Subject $it " },
            description = long, seriesName = "  ", seriesPosition = 20_000,
        ).withinServerLimits()
        assertThat(listOf(sent.title, sent.author, sent.language, sent.isbn, sent.publisher, sent.publishDate, sent.description)
            .map { it?.length }).containsExactly(512, 512, 32, 64, 256, 32, 4096).inOrder()
        assertThat(sent.subjects).isEqualTo(List(64) { "Subject $it" })
        assertThat(sent.seriesName).isNull()
        assertThat(sent.seriesPosition).isNull()

        val ordinary = MetadataBundle("Dune", "Frank Herbert", subjects = listOf("Deserts"), seriesPosition = 1, seriesIndex = 1.5)
        assertThat(ordinary.withinServerLimits()).isEqualTo(ordinary)
    }
}
