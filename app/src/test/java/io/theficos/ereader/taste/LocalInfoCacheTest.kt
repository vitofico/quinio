package io.theficos.ereader.taste

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalInfoCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private val inspected = mutableListOf<String>()
    private val stored by lazy { File(tmp.root, "taste.json") }
    private val book by lazy { tmp.newFile("book.epub") }

    private fun cache(version: Int = 1) = LocalInfoCache(stored, version) { file, read ->
        inspected += "${file.name} $read"
        LocalInfo(listOf("Politics"), "it", if (read) "light" else null, read)
    }

    @Test fun `a book is opened again only when its text is wanted or the rules changed`() {
        val first = cache()
        first.get("a", book, false)
        first.save()
        assertThat(cache().get("a", book, false)).isEqualTo(LocalInfo(listOf("Politics"), "it", null, false))
        assertThat(inspected).containsExactly("book.epub false")

        val second = cache()
        val sampled = second.get("a", book, true)
        second.save()
        assertThat(cache().get("a", book, false)).isEqualTo(sampled)
        assertThat(cache().get("a", book, true)).isEqualTo(sampled)
        assertThat(inspected).containsExactly("book.epub false", "book.epub true").inOrder()

        cache(version = 2).get("a", book, false)
        assertThat(inspected).hasSize(3)
    }

    @Test fun `removed books are forgotten and a damaged file starts afresh`() {
        cache().run {
            get("a", book, false)
            get("gone", book, false)
            retain(setOf("a"))
            save()
        }
        assertThat(stored.readText()).doesNotContain("gone")
        stored.writeText("{")
        assertThat(cache().get("a", book, false)).isNotNull()
        assertThat(cache().get("b", File(tmp.root, "absent.epub"), false)).isNull()
    }
}
