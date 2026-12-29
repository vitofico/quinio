package io.theficos.ereader.core.metadata

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Test

class EpubReadingTest {
    private fun withEpub(css: String, first: String = "aux", check: (File) -> Unit) {
        val file = File.createTempFile("reading", ".epub")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                fun entry(name: String, text: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
                entry("META-INF/container.xml", "<container><rootfiles><rootfile full-path='book.opf'/></rootfiles></container>")
                entry("book.opf", """
                    <package><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                      <dc:title>The Tempest</dc:title><dc:identifier>isbn:9780306406157</dc:identifier>
                      <dc:description>A storm at sea.</dc:description>
                      <meta property="belongs-to-collection" id="a">Publisher Set</meta>
                      <meta property="collection-type" refines="#a">set</meta>
                      <meta property="belongs-to-collection" id="b">Series</meta>
                      <meta property="collection-type" refines="#b">series</meta>
                      <meta property="group-position" refines="#b">2</meta>
                    </metadata><manifest>
                      <item id="aux" href="missing.xhtml"/><item id="main" href="read.xhtml"/>
                    </manifest><spine><itemref idref="$first" linear="no"/><itemref idref="main"/></spine></package>
                """)
                entry("read.xhtml", """<html><head><link rel="stylesheet" href="style.css"/></head><body>Hi</body></html>""")
                entry("style.css", css)
            }
            check(file)
        } finally {
            file.delete()
        }
    }

    @Test fun resolvesQuotedRootfileIdentifiersAndTypedCollections() {
        assertThat(Isbn.toIsbn13("1234567890128")).isNull()
        withEpub("p{}") { file ->
            val book = readOpfBundle(file, "Fallback")
            assertThat(book.title).isEqualTo("The Tempest")
            assertThat(book.isbn).isEqualTo("9780306406157")
            assertThat(book.seriesName).isEqualTo("Series")
            assertThat(book.seriesPosition).isEqualTo(2)
            // The book page extracts from the raw document, with its own title as the fallback.
            val page = OpfMetadataExtractor.extract(checkNotNull(readOpfBytes(file)), "Fallback")
            assertThat(page).isEqualTo(book)
            assertThat(page.description).isEqualTo("A storm at sea.")
        }
    }

    @Test fun offlineChecksLinearStartAndActualFontResources() {
        withEpub("/* url(old.ttf) */") {
            assertThat(checkOfflineChapter(it, null)).isEqualTo(OfflineChapter.READY)
        }
        withEpub("@font-face{src:url(missing.woff2?v=1)}") {
            assertThat(checkOfflineChapter(it, null)).isEqualTo(OfflineChapter.PARTIAL)
        }
        withEpub("p{}", "unknown") {
            assertThat(checkOfflineChapter(it, null)).isEqualTo(OfflineChapter.DAMAGED)
        }
    }
}
