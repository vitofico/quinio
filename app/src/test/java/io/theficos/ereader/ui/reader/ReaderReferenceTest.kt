package io.theficos.ereader.ui.reader

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReaderReferenceTest {
    @Test fun `wire format identifies an edition and positive chapter and block numbers only`() {
        val code = ReaderReference.parse(" q1-ABCDEF012345-3-7 ")
        assertThat(code).isEqualTo(ReaderReference("abcdef012345", 3, 7))
        assertThat(code.toString()).isEqualTo("Q1-abcdef012345-3-7")
        listOf("0-2", "3-0", "9999999999999-2", "4-5 extra", "5-6-notes").forEach {
            assertThat(ReaderReference.parse("Q1-abcdef012345-$it")).isNull()
        }
    }
}
