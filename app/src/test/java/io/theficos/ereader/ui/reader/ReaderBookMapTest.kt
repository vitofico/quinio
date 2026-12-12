package io.theficos.ereader.ui.reader

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ReaderBookMapTest {
    private val order = List(100) { Locator(Url("c$it.xhtml")!!, MediaType.XHTML, title = "Title $it") }

    @Test fun pastMentionsExcludeTheBoundaryAndAllFutureContext() = runTest {
        val file = fixture()
        try {
            suspend fun past(anchor: String?) = readPastMentions(file.path, order, order[1], anchor, "Ada", 0)
            val hits = past("Current line")
            assertThat(hits).hasSize(2)
            assertThat(hits.map { it.text.highlight }).containsExactly("Ada", "Ada")
            hits.forEach {
                assertThat(it.title).isNull()
                assertThat(it.toJSON().toString()).doesNotContain("spoiler")
                assertThat(it.toJSON().toString()).doesNotContain("Current line")
            }
            assertThat(past(null)).hasSize(1)
            assertThat(past("Ada")).hasSize(1)
            assertThat(past("Unverified")).hasSize(1)
        } finally { file.delete() }
    }

    @Test fun previewReadsFiveNestedSectionsWithoutNavigating() {
        val file = fixture()
        try {
            val chapters = order.mapIndexed { index, locator ->
                ReaderChapter("Section $index", index % 4, locator.copy(
                    locations = Locator.Locations(fragments = listOf("preview")),
                ))
            }
            val sections = mapSections(chapters, order)
            assertThat(sections).isEqualTo(chapters)
            for (index in listOf(0, 7, 29, 78, 99)) {
                assertThat(previewSection(file.path, sections[index].locator)).isEqualTo("Opening $index")
            }
        } finally { file.delete() }
    }

    private fun fixture(): File {
        val file = File.createTempFile("map", ".epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(key: String, data: String) {
                zip.putNextEntry(ZipEntry(key))
                zip.write(data.toByteArray())
                zip.closeEntry()
            }
            add("META-INF/container.xml", """<container><rootfile full-path="package.opf"/></container>""")
            val items = order.indices.joinToString("") { """<item id="c$it" href="c$it.xhtml"/>""" }
            val refs = order.indices.joinToString("") { """<itemref idref="c$it"/>""" }
            add("package.opf", "<package><manifest>$items</manifest><spine>$refs</spine></package>")
            for (index in order.indices) {
                val prose = when (index) {
                    0 -> "Ada arrived. <script>Ada spoiler</script>"
                    1 -> "Here is Ada. <p>Current line</p> Ada spoiler."
                    else -> "Ada spoiler."
                }
                add("c$index.xhtml", """<html><body><p id="preview">Opening $index</p>$prose</body></html>""")
            }
        }
        return file
    }
}
