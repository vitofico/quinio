package io.theficos.ereader

import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.fragment.app.Fragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.theficos.ereader.core.model.HighlightColour
import io.theficos.ereader.core.model.Progress
import io.theficos.ereader.data.sync.SyncResult
import io.theficos.ereader.reader.evaluateReaderJavascript
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator

/** Test-only driver; uses the installed app's Room repositories, Readium and network transport. */
@RunWith(AndroidJUnit4::class)
class HandoffInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun handoff() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val context = instrumentation.targetContext
        val container = (context.applicationContext as EReaderApp).container
        suspend fun savedPassage() = container.highlightRepository
            .observe(container.documentRepository.observeLibrary().first().single().identity)
            .first().single()

        val phase = requireNotNull(args.getString("phase"))
        if (phase == "seed") {
            container.credentialStore.saveBearerAccount(
                baseUrl = requireNotNull(args.getString("server")),
                email = "handoff@example.invalid",
                token = requireNotNull(args.getString("token")),
                accountId = requireNotNull(args.getString("account")),
            )
            container.welcomePreferencesStore.markCompleted()
            val epub = File(context.cacheDir, "handoff.epub")
            instrumentation.context.assets.open("selection.epub").use { input ->
                epub.outputStream().use { input.copyTo(it) }
            }
            container.sideloadImporter.import(Uri.fromFile(epub), "selection.epub")
            val document = container.documentRepository.observeLibrary().first().single()
            var navigator: EpubNavigatorFragment? = null
            lateinit var captured: Locator
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.waitUntil(30_000) {
                    runCatching { compose.onAllNodesWithText(document.title).onFirst().performClick(); true }.getOrDefault(false)
                }
                compose.waitUntil(30_000) {
                    scenario.onActivity { activity -> navigator = findNavigator(activity.supportFragmentManager.fragments) }
                    navigator != null
                }
                val script = context.assets.open("quire-structural-anchors.js").bufferedReader().use { it.readText() }
                compose.waitUntil(30_000) {
                    runBlocking {
                        withContext(Dispatchers.Main) {
                            val view = navigator ?: return@withContext false
                            val href = view.currentLocator.value.href.toString()
                            val operation = """(function() {
                              $script
                              const element = document.getElementById('intro');
                              if (!element) return null;
                              const range = document.createRange(); range.selectNodeContents(element);
                              const selection = window.getSelection(); selection.removeAllRanges(); selection.addRange(range);
                              return window.quireStructuralAnchors.capture(${JSONObject.quote(href)});
                            })()"""
                            val raw = evaluateReaderJavascript(view, operation, href)?.value ?: return@withContext false
                            val snapshot = runCatching { JSONObject(raw) }.getOrNull() ?: return@withContext false
                            val anchor = snapshot.optJSONObject("anchor") ?: return@withContext false
                            val text = snapshot.optJSONObject("text")?.let(Locator.Text::fromJSON) ?: return@withContext false
                            val page = view.currentLocator.value
                            captured = page.copy(text = text, locations = page.locations.copy(
                                otherLocations = page.locations.otherLocations + ("quireDomRange" to anchor.toString()),
                            ))
                            true
                        }
                    }
                }
                container.highlightRepository.create(document, captured.toJSON().toString(), requireNotNull(captured.text.highlight), HighlightColour.YELLOW, "Android offline — café 字")
            }
            container.progressRepository.save(Progress(document.id, captured.toJSON().toString(), captured.locations.totalProgression ?: 0.0, System.currentTimeMillis()))
            assertEquals("Android offline — café 字", savedPassage().comment)
        } else if (phase == "offline") {
            assertFalse(container.syncOrchestrator.runOnce() is SyncResult.Success)
            assertEquals("Android offline — café 字", savedPassage().comment)
        } else {
            assertTrue("Actual sync must succeed", container.syncOrchestrator.runOnce() is SyncResult.Success)
            if (phase == "verify") {
                val note = savedPassage()
                assertEquals("Web return — café 字", note.comment)
                assertEquals("This original synthetic book exists only to test selection and highlighting.", note.text)
                assertTrue(note.locator.contains("quireDomRange"))
                val document = container.documentRepository.observeLibrary().first().single()
                val progress = requireNotNull(container.progressRepository.get(document.id))
                assertTrue(progress.locator.contains("chapter-2.xhtml"))
                assertTrue(progress.percent >= .49)
            } else assertEquals("push", phase)
        }
    }

    private fun findNavigator(fragments: List<Fragment>): EpubNavigatorFragment? {
        for (fragment in fragments) {
            if (fragment is EpubNavigatorFragment) return fragment
            findNavigator(fragment.childFragmentManager.fragments)?.let { return it }
        }
        return null
    }
}
