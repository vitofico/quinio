package io.theficos.ereader

import androidx.fragment.app.Fragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.theficos.ereader.notify.Notifier
import io.theficos.ereader.reader.evaluateReaderJavascript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment

/** Run on the current client after HandoffInstrumentedTest's verify phase. */
@RunWith(AndroidJUnit4::class)
class PassiveReopenInstrumentedTest {
    @Test fun passiveReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = (context.applicationContext as EReaderApp).container
        val book = container.documentRepository.observeLibrary().first().single()
        val saved = requireNotNull(container.progressRepository.get(book.id))
        assertTrue("Expected a web-synced point", saved.locator.contains("chapter-2.xhtml"))
        val intent = Notifier.openIntent(context, "reminder") {
            putExtra("io.theficos.quire.extra.BOOK_ID", book.id)
        }
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            withTimeout(45_000) {
                var ready = false
                while (!ready) {
                    var reader: EpubNavigatorFragment? = null
                    scenario.onActivity { reader = findNavigator(it.supportFragmentManager.fragments) }
                    ready = withContext(Dispatchers.Main) {
                        val view = reader ?: return@withContext false
                        val href = view.currentLocator.value.href.toString()
                        href.contains("chapter-2.xhtml") &&
                            evaluateReaderJavascript(view, "!!document.body.innerText.trim()", href)?.value == "true"
                    }
                    if (!ready) delay(100)
                }
            }
            delay(2_000) // Wait past the progress debounce after the chapter has rendered.
            assertEquals("Passive restore edited progress", saved, container.progressRepository.get(book.id))
        }
        delay(1_200)
        assertEquals("Closing an untouched book edited progress", saved, container.progressRepository.get(book.id))
    }

    private fun findNavigator(fragments: List<Fragment>): EpubNavigatorFragment? {
        for (fragment in fragments) {
            if (fragment is EpubNavigatorFragment) return fragment
            findNavigator(fragment.childFragmentManager.fragments)?.let { return it }
        }
        return null
    }
}
