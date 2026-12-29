package io.theficos.ereader.ui.reader

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator
import io.theficos.ereader.ui.copyText
import io.theficos.quire.R

/** Keeps native selection lifetime separate from the colour picker and clipboard operation. */
internal class ReaderSelectionController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val navigator: () -> EpubNavigatorFragment?,
    private val captureHighlight: suspend () -> Locator?,
    private val onHighlight: (Locator) -> Unit,
    private val onMessage: (Int) -> Unit,
    private val onSelectionChanged: (Boolean) -> Unit,
    private val bookTitle: String,
    private val bookAuthor: String?,
    private val readSelection: suspend (EpubNavigatorFragment) -> Locator? = { it.currentSelection()?.locator },
) : ActionMode.Callback {
    private var active: ActionMode? = null
    private var capture: Job? = null
    private var generation = 0
    private var closed = false
    private var textApps = emptyList<ActivityInfo>()

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        if (closed) return false
        capture?.cancel()
        generation++
        active = mode
        menu.clear()
        menu.add(Menu.NONE, HIGHLIGHT, 0, context.getString(R.string.reader_highlight))
        menu.add(Menu.NONE, QUOTE, 1, context.getString(R.string.reader_copy_as_quote))
        menu.add(Menu.NONE, android.R.id.copy, 2, context.getString(android.R.string.copy))
        menu.add(Menu.NONE, android.R.id.selectAll, 3, context.getString(android.R.string.selectAll))
        menu.add(Menu.NONE, SHARE, 4, context.getString(R.string.discuss_share))
        // What Android offers on selected text everywhere else: translate, look up, read aloud.
        textApps = context.packageManager.queryIntentActivities(processText(), 0).map { it.activityInfo }.filter { it.exported }
        textApps.forEachIndexed { index, app ->
            menu.add(Menu.NONE, TEXT_APPS + index, 5 + index, app.loadLabel(context.packageManager))
        }
        onSelectionChanged(true)
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        if (closed) return false
        val nav = navigator() ?: return false
        if (item.itemId == android.R.id.selectAll) {
            scope.launch { nav.evaluateJavascript("document.execCommand('selectAll');") }
            return true
        }
        val textApp = textApps.getOrNull(item.itemId - TEXT_APPS)
        if (textApp == null && item.itemId !in setOf(HIGHLIGHT, QUOTE, SHARE, android.R.id.copy)) return false
        val failure = when {
            item.itemId == HIGHLIGHT -> R.string.reader_selection_unavailable
            item.itemId == SHARE || textApp != null -> R.string.reader_text_send_failed
            else -> R.string.reader_copy_failed
        }
        capture?.cancel()
        val token = generation
        capture = scope.launch {
            try {
                // Neither the action mode nor selection may be closed until this round trip ends.
                val selected = if (item.itemId == HIGHLIGHT) captureHighlight() else readSelection(nav)
                if (closed || navigator() !== nav || active !== mode || generation != token) return@launch
                val text = selected?.text?.highlight
                if (text.isNullOrBlank()) {
                    onMessage(failure)
                    return@launch
                }
                if (item.itemId == HIGHLIGHT) {
                    finish(mode, nav, token)
                    onHighlight(selected ?: return@launch)
                } else if (item.itemId == SHARE) {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, null))
                    finish(mode, nav, token)
                } else if (textApp != null) {
                    context.startActivity(
                        processText().setClassName(textApp.packageName, textApp.name)
                            .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                            .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true),
                    )
                    finish(mode, nav, token)
                } else {
                    val quote = item.itemId == QUOTE
                    val value = if (quote) formatBookQuote(text, bookTitle, bookAuthor) else text
                    val label = context.getString(if (quote) R.string.reader_book_quote else android.R.string.copy)
                    val confirm = context.copyText(label, value)
                    finish(mode, nav, token)
                    if (confirm) onMessage(if (quote) R.string.reader_quote_copied else R.string.reader_text_copied)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!closed && active === mode && generation == token) onMessage(failure)
            }
        }
        return true
    }

    private fun processText() = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")

    private fun finish(mode: ActionMode, nav: EpubNavigatorFragment, token: Int) {
        mode.finish()
        if (navigator() === nav && generation == token && active == null) nav.clearSelection()
    }

    override fun onDestroyActionMode(mode: ActionMode) {
        if (active === mode) {
            active = null
            if (!closed) onSelectionChanged(false)
        }
    }

    fun dismissSelection(): Boolean {
        val hadSelection = active != null
        capture?.cancel()
        val token = ++generation
        active?.finish()
        if (generation == token) {
            active = null
            navigator()?.clearSelection()
            if (!closed) onSelectionChanged(false)
        }
        return hadSelection
    }

    fun close() {
        closed = true
        dismissSelection()
    }

    private companion object {
        const val HIGHLIGHT = 14301
        const val QUOTE = 14302
        const val SHARE = 14303
        const val TEXT_APPS = 14400
    }
}

internal fun formatBookQuote(text: String, title: String, author: String?): String {
    val attribution = listOfNotNull(title.trim().takeIf(String::isNotEmpty), author?.trim()?.takeIf(String::isNotEmpty))
        .joinToString(", ")
    return "“${text.trim()}”" + if (attribution.isEmpty()) "" else "\n— $attribution"
}
