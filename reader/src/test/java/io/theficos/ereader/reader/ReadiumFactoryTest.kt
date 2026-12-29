package io.theficos.ereader.reader

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.readium.r2.shared.util.data.ReadError
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ReadiumFactoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val factory = ReadiumFactory(ApplicationProvider.getApplicationContext())
    private fun file(name: String) = File(tmp.root, "Very Private Shelf").apply { mkdirs() }.resolve(name)
    private val epub = javaClass.getResourceAsStream("/highlights/selection.epub")!!.readBytes()
    private fun open(file: File) = runBlocking { factory.open(EpubAsset(1, file, "Very Private Title")) }

    @Test fun `neither the log nor an error names the book`() {
        val good = file("a.epub").apply { writeBytes(epub) }
        val title = open(good).run { metadata.title!!.also { close() } }
        val errors = listOf(file("gone.epub"), file("b.epub").apply { writeText("not a book") }).map { broken ->
            runCatching { open(broken) }.exceptionOrNull()!!.message!!
        }

        for (text in errors + ShadowLog.getLogs().mapNotNull { it.msg }) {
            assertThat(text).doesNotContain("Very Private")
            assertThat(text).doesNotContain(title)
        }
        assertThat(ShadowLog.getLogsForTag("ReadiumFactory").map { it.msg }.filter { it.startsWith("opened in ") }).hasSize(1)
    }

    @Test fun `a page still loading when its book closes fails instead of crashing`() {
        val book = open(file("a.epub").apply { writeBytes(epub) })
        val page = book.get(book.readingOrder.first())!!
        assertThat(runBlocking { book.get(book.readingOrder.first())!!.read() }.isSuccess).isTrue()
        book.close()
        // Readium closes the file in the background, so a read just after may still succeed.
        val failure = runBlocking {
            withTimeout(10_000) {
                while (page.read().isSuccess) delay(5)
                page.read().failureOrNull()
            }
        }
        assertThat(failure).isInstanceOf(ReadError.Access::class.java)
    }
}
