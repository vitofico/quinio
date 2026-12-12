package io.theficos.ereader.ui.bookdetail

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.ai.Citation
import org.junit.Test

class ClaimSourcesTest {
    @Test fun inventedAndModelIdsCannotSupportClaims() {
        val author = Citation("wikipedia", "Author", "https://example.org/author", matchScope = "author")
        val sources = listOf(author, Citation("model", "Unverified work"))
        assertThat(claimSources(listOf(0, 3, 1, 2, 1), sources)).containsExactly(author)
        assertThat(claimSources(null, sources)).isEmpty()
        assertThat(claimSources(listOf(2, 3), sources)).isEmpty()
    }
}
