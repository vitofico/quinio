package io.theficos.ereader.ui.editions

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.identity.contentHash
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.HighlightColour
import io.theficos.ereader.data.local.HighlightRepository
import io.theficos.ereader.data.local.db.DocumentEntity
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.reader.HighlightLocation
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class EditionReviewTest {
    private val quote = "the sea 🌊"
    private val text = "Yesterday at the edge of $quote we found an amber stone."
    private val ns = "http://www.w3.org/1999/xhtml"

    // Equivalent to JSON.stringify(contentTree(body)) for <body><p>text</p></body>.
    private fun hash(value: String) = digest("""[1,"$ns","body",[[1,"$ns","p",[[3,"$value"]]]]]""")

    private val sourceLocator = buildJsonObject {
        put("href", "old.xhtml")
        put("type", "application/xhtml+xml")
        putJsonObject("text") { put("highlight", quote) }
        putJsonObject("locations") {
            val at = text.indexOf(quote)
            put("quireDomRange", """{"version":3,"href":"old.xhtml","quote":"$quote","rangeText":"$quote",
                "documentHash":"${hash(text)}","start":{"path":[0,0],"nodeType":3,"offset":$at},
                "end":{"path":[0,0],"nodeType":3,"offset":${at + quote.length}}}""")
        }
    }.toString()

    @Test fun comparisonNeverWritesAndUndoOnlyRemovesAnUnchangedAcceptedCopy() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, EReaderDatabase::class.java).allowMainThreadQueries().build()
        val files = mutableListOf<File>()
        suspend fun book(name: String, passage: String): Document {
            val file = File.createTempFile("review", ".epub").also(files::add)
            ZipOutputStream(file.outputStream()).use { zip ->
                fun add(key: String, value: String) {
                    zip.putNextEntry(ZipEntry(key))
                    zip.write(value.encodeToByteArray())
                    zip.closeEntry()
                }
                add("META-INF/container.xml", """<container><rootfile full-path="main.opf"/></container>""")
                add("main.opf", """<package><manifest><item id="one" href="$name.xhtml"/></manifest>
                    <spine><itemref idref="one"/></spine></package>""")
                add("$name.xhtml", """<html xmlns="$ns"><body><p>$passage</p></body></html>""")
            }
            val hash = contentHash(file)
            val id = db.documentDao().insert(DocumentEntity(metadataId = null, contentHash = hash,
                title = name, author = null, downloadUrl = "", localPath = file.path, coverPath = null, downloadedAt = 1))
            return Document(id, DocumentIdentity(contentHash = hash), name, null, "", file.path, null, 1)
        }
        try {
            var owner = "me"
            val repo = HighlightRepository(db.highlightDao(), scopeProvider = { owner })
            val source = book("old", text)
            val revised = "New opening. $text"
            val target = book("new", revised)
            val mark = repo.create(source, sourceLocator, quote, HighlightColour.GREEN, "My note")
            suspend fun compare(to: Document) = compareEditions(source, to, listOf(mark)).single()
            val candidate = compare(target)
            val location = checkNotNull(HighlightLocation.parse(checkNotNull(candidate.locator)))
            assertThat(location.path).containsExactly(0, 0)
            assertThat(location.offset).isEqualTo(revised.indexOf(quote))
            assertThat(candidate.locator).contains(hash(revised))
            assertThat(compare(book("repeated", "$text $text")).multiple).isTrue()
            assertThat(compare(book("changed", "I like $quote and nothing more.")).locator).isNull()
            assertThat(compare(book("missing", "No quotation")).locator).isNull()
            assertThat(compare(book("translated", "Ayer junto al mar")).locator).isNull()
            val preferences = app.getSharedPreferences("editions_test", Context.MODE_PRIVATE)
            var commits = 0
            fun store() = EditionCopies(db, preferences, { owner }, { commits++ })
            suspend fun active() = db.highlightDao().observeNotebook("me").first()
            assertThat(active()).hasSize(1)
            val receipt = store().accept("me", source, target, candidate)
            assertThat(receipt.copyId).isNotEqualTo(mark.id)
            assertThat(active()).hasSize(2)
            assertThat(active().first { it.id == receipt.copyId }.comment).isEqualTo("My note")
            assertThat(runCatching { store().accept("me", source, target, candidate) }.isFailure).isTrue()
            owner = "other"
            assertThat(store().history(owner)).isEmpty()
            assertThat(runCatching { store().undo("me", receipt) }.isFailure).isTrue()
            owner = "me"
            store().undo(owner, store().history(owner).single())
            assertThat(active().single().id).isEqualTo(mark.id)
            val second = store().accept(owner, source, target, candidate)
            repo.setComment(second.copyId, "Edited copy")
            repo.setComment(mark.id, "Edited original")
            assertThat(runCatching { store().undo(owner, second) }.isFailure).isTrue()
            assertThat(active().map { it.comment }).containsExactly("Edited copy", "Edited original")
            assertThat(commits).isEqualTo(3)
            assertThat(db.progressDao().ownedBy(owner)).isEmpty()
        } finally {
            db.close()
            files.forEach { it.delete() }
        }
    }
}
