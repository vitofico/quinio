package io.theficos.ereader.ui.library

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.identity.contentHash
import io.theficos.ereader.core.metadata.OfflineChapter
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.core.model.HighlightColour
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [33], application = android.app.Application::class)
class ReadingPlanTest {
    @Test fun portableSearchesPreserveFacetsAndOrdering() {
        for (sort in listOf("Year", "Rating", "Progress", "Imported", "Words")) {
            val raw = """{"format":"quinio-reading-lists","version":1,"queue":[],"collections":[],"searches":[
                {"sort":"$sort","filter":"Unread","search":"x","facets":{"language":"es","downloaded":true}},
                {"sort":"$sort","filter":"Unread","search":"x","reverse":true}]}"""
            val plan = ReadingPlan.decode(raw)
            assertThat(plan.searches).hasSize(2)
            assertThat(plan.encode(true)).contains("downloaded")
            assertThat(plan.encode(true)).contains("reverse")
            assertThat(ReadingPlan.decode(plan.encode(true))).isEqualTo(plan)
        }
    }

    @Test fun listTransfersPreserveUnmatchedBooksAndDoNotDuplicateRows() {
        val hashes = listOf("1", "f", "b").map { it.repeat(32) }
        val plan = ReadingPlan(hashes, mapOf("Estiu" to hashes.reversed()))
        val imported = ReadingPlan.decode(plan.encode())
        assertThat(imported).isEqualTo(plan)
        assertThat(ReadingPlan.decode(plan.encode().replace(hashes.last(), hashes.last().uppercase()))).isEqualTo(plan)
        assertThat(imported.merge(imported)).isEqualTo(plan)
        assertThat(runCatching { ReadingPlan.decode(plan.encode().replace(hashes.last(), "/tmp/book")) }.isFailure).isTrue()
    }

    @Test fun chapterCheckDistinguishesMissingPartialMalformedAndBadPosition() {
        val file = File.createTempFile("offline", ".epub")
        try {
            val good = book(file, "<html><body>Read</body></html>")
            val target = """{"href":"Book/one.xhtml","type":"application/xhtml+xml","locations":{}}"""
            assertThat(checkBook(good, target)).isEqualTo(OfflineChapter.READY)
            assertThat(checkBook(good, null)).isEqualTo(OfflineChapter.READY)
            assertThat(checkBook(good, "{}")).isEqualTo(OfflineChapter.POSITION)
            assertThat(checkBook(good, target.replace("{}", "null"))).isEqualTo(OfflineChapter.POSITION)
            assertThat(checkBook(good, target.replace("{}", """{"totalProgression":2}"""))).isEqualTo(OfflineChapter.POSITION)
            assertThat(checkBook(good, target.replace("application/xhtml+xml", "text/plain"))).isEqualTo(OfflineChapter.POSITION)
            assertThat(checkBook(good, target.replace("one", "missing"))).isEqualTo(OfflineChapter.POSITION)
            assertThat(checkBook(book(file, """<html><body><img src="absent.png"/></body></html>"""), target))
                .isEqualTo(OfflineChapter.PARTIAL)
            assertThat(checkBook(book(file, "<html><body>"), target)).isEqualTo(OfflineChapter.DAMAGED)
            file.delete()
            assertThat(checkBook(good, target)).isEqualTo(OfflineChapter.MISSING)
        } finally { file.delete() }
    }

    @Test fun recapIgnoresLaterOverlappingUnverifiableDeletedAndOtherEditions() {
        val file = File.createTempFile("recap", ".epub")
        try {
            val book = book(file, "<html><body>Before Deleted Other Overlap Here Spoiler</body></html>")
            fun quote(place: Double, text: String) = Highlight("$place", book.identity,
                """{"href":"Book/one.xhtml","text":{"highlight":"$text"},"locations":{"totalProgression":$place}}""",
                text, HighlightColour.GREEN, "Title", null, 0, 0)
            val rows = listOf(quote(.2, "Before"), quote(.8, "Spoiler"), quote(.25, "Deleted").copy(deletedAt = 3),
                quote(.3, "Other").copy(identity = DocumentIdentity(contentHash = "other")),
                quote(.35, "Missing"), quote(.37, "Overlap Here"), quote(.38, "Spoiler"))
            val current = quote(.4, "Here").locator
            val pause = io.theficos.ereader.data.local.db.MemoryBookmark(requireNotNull(book.identity.contentHash),
                "me", quote(.8, "Spoiler").locator, "Future", "Spoiler", 0)
            assertThat(verifiedRecap(book, current, pause, rows)).containsExactly("Before")
            assertThat(verifiedRecap(book, "{}", pause, rows)).isEmpty()
            assertThat(verifiedRecap(book, current, pause.copy(locator = current), rows)).containsExactly("Future", "Before")
            file.writeText("a different edition")
            assertThat(verifiedRecap(book, current, pause, rows)).isEmpty()
        } finally { file.delete() }
    }

    private fun book(file: File, page: String): Document {
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, data: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data.encodeToByteArray())
                zip.closeEntry()
            }
            add("META-INF/container.xml", """<container><rootfile full-path="Book/book.opf"/></container>""")
            add("Book/book.opf", """<package><manifest><item id="one" href="one.xhtml"/></manifest>
                <spine><itemref idref="one"/></spine></package>""")
            add("Book/one.xhtml", page)
        }
        return Document(1, DocumentIdentity(contentHash = contentHash(file)), "Book", null, "", file.path, null, 0)
    }
}
