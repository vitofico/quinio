package io.theficos.ereader.taste

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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

    @Test fun `a book that could not be read once is read again after the next start`() {
        book.writeText("not readable now")
        LocalInfoCache(stored).run {
            assertThat(get("a", book, true)!!.subjects).isEmpty()
            save()
        }
        val opf = """<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:subject>Politics</dc:subject></metadata></package>"""
        ZipOutputStream(book.outputStream()).use { zip ->
            for ((name, text) in listOf(
                "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""",
                "book.opf" to opf,
            )) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
            }
        }
        LocalInfoCache(stored).run {
            assertThat(get("a", book, true)!!.subjects).containsExactly("Politics")
            save()
        }
        assertThat(stored.readText()).contains("Politics")
    }
}
