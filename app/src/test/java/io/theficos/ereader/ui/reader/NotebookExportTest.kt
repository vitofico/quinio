package io.theficos.ereader.ui.reader

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.Highlight
import io.theficos.ereader.core.model.HighlightColour
import kotlinx.serialization.json.*
import org.junit.Test

class NotebookExportTest {
    val quote = Highlight("a16daed0-0e91-4efb-9077-c009d2e90000",
        DocumentIdentity(contentHash = "0123456789abcdef0123456789abcdef"),
        """{"href":"a b.xhtml","text":{"before":"${"😀".repeat(75)}","after":"海"}}""",
        "海 · Mañana 🌊", HighlightColour.YELLOW, "L’isola", "Ada Reader", 1, 1, comment = "My private note")
    @Test fun nativeExportMatchesSharedFixtureWithoutCommentsOrLocation() {
        val golden = checkNotNull(javaClass.getResource("/notebook.v1.json")).readText()
        val exported = exportNotebook(listOf(quote, quote.copy(deletedAt = 2)), NotebookFormat.JSON, false, false)
        assertThat(Json.parseToJsonElement(exported)).isEqualTo(Json.parseToJsonElement(golden))
    }
    @Test fun webAnnotationUsesOnlyBoundedUnicodeContext() {
        val raw = exportNotebook(listOf(quote), NotebookFormat.ANNOTATION, false, true)
        val target = Json.parseToJsonElement(raw).jsonArray.single().jsonObject.getValue("target").jsonObject
        assertThat(target.getValue("source").jsonPrimitive.content).endsWith("#a%20b.xhtml")
        assertThat(target.getValue("selector").jsonObject.getValue("prefix").jsonPrimitive.content).isEqualTo("😀".repeat(64))
        assertThat(raw).doesNotContain("My private note")
        assertThat(exportNotebook(listOf(quote), NotebookFormat.ANNOTATION, true, false)).doesNotContain("prefix")
    }
    @Test fun deckHonoursDueDatesAndSearchHonoursQuotes() {
        val rows = List(8) { quote.copy(id = it.toString()) }
        assertThat(duePassages(rows, 1) { if (it == "1") 2 else 1 })
            .containsExactly("0", "2", "3", "4", "5").inOrder()
        assertThat(duePassages(listOf(quote.copy(deletedAt = 1)), 4) { 0 }).isEmpty()
        assertThat(searchNotebook(rows, "  note   Ada   ")).hasSize(8)
        assertThat(searchNotebook(rows, "\"note private\"")).isEmpty()
        assertThat(searchNotebook(rows, "\"private note\"")).hasSize(8)
    }
}
