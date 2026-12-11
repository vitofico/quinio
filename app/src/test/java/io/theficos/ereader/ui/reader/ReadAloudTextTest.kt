package io.theficos.ereader.ui.reader

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class ReadAloudTextTest {
    @Test fun `sentence speech preserves inline punctuation and bounds very long utterances`() {
        assertThat(speechSentences("One sentence. Another sentence!", Locale.ENGLISH)).containsExactly("One sentence.", "Another sentence!").inOrder()
        val long = "a".repeat(8000)
        val parts = speechSentences(long, Locale.ENGLISH)
        assertThat(parts.joinToString("")).isEqualTo(long)
        assertThat(parts.all { it.length <= 2000 }).isTrue()
        val emoji = "a".repeat(1999) + "\uD83D\uDE00" + "b".repeat(2000)
        val safeParts = speechSentences(emoji, Locale.ENGLISH)
        assertThat(safeParts.joinToString("")).isEqualTo(emoji)
        assertThat(safeParts.none { Character.isHighSurrogate(it.last()) || Character.isLowSurrogate(it.first()) }).isTrue()
        assertThat(speechSentences(" \n ", Locale.ENGLISH)).isEmpty()
    }
}
