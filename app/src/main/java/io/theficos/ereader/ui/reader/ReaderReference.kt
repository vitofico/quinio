package io.theficos.ereader.ui.reader

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.theficos.ereader.ui.components.StatusText
import io.theficos.ereader.ui.copyText
import io.theficos.quire.R

/** Matches web/src/reader/Reference.tsx. Both numbers are one-based in the copied text. */
internal data class ReaderReference(val edition: String, val chapter: Int, val block: Int) {
    override fun toString() = "Q1-$edition-$chapter-$block"

    companion object {
        private val pattern = Regex("Q1-([a-f0-9]{12})-([1-9][0-9]*)-([1-9][0-9]*)", RegexOption.IGNORE_CASE)
        fun parse(value: String): ReaderReference? {
            val (edition, chapter, block) = pattern.matchEntire(value.trim())?.destructured ?: return null
            return ReaderReference(edition.lowercase(), chapter.toIntOrNull() ?: return null, block.toIntOrNull() ?: return null)
        }
    }
}

/** With no target return the first visible block number. For navigation create a local
 * Readium anchor, never including chapter or note text in the copied reference. */
internal fun referenceScript(block: Int? = null): String = """
    (function () {
      var selector = 'p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,dt,dd';
      var candidates = document.body.querySelectorAll(selector);
      var target = ${block ?: 0};
      var count = 0;
      for (var i = 0; i < candidates.length; i++) {
        var node = candidates[i];
        if (!node.textContent.trim() || node.querySelector(selector) ||
            node.closest('[hidden],[aria-hidden="true"]')) continue;
        count++;
        if (target === 0) {
          var rects = node.getClientRects();
          for (var j = 0; j < rects.length; j++) {
            var r = rects[j];
            if (r.bottom > 0 && r.top < document.documentElement.clientHeight &&
                r.right > 0 && r.left < document.documentElement.clientWidth) return count;
          }
        } else if (count === target) {
          var path = [];
          for (var n = node; n.parentElement; n = n.parentElement) {
            var child = Array.prototype.indexOf.call(n.parentElement.children, n) + 1;
            path.unshift(':nth-child(' + child + ')');
          }
          return { cssSelector: [':root'].concat(path).join(' > '), text: node.textContent };
        }
      }
      return null;
    })()
""".trimIndent()

@Composable
internal fun ReferenceControls(
    edition: String, position: org.readium.r2.shared.publication.Locator?, currentReference: suspend () -> String?, open: (ReaderReference) -> Boolean,
) {
    val context = LocalContext.current
    val label = stringResource(R.string.reader_reference)
    var current by remember(edition, position) { mutableStateOf<String?>(null) }
    var input by remember(edition) { mutableStateOf("") }
    var notice by remember(edition) { mutableStateOf<Int?>(null) }
    LaunchedEffect(edition, position) { current = currentReference() }
    current?.let { code ->
        Text(code, style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = {
            notice = if (context.copyText(label, code)) R.string.reader_reference_copied else null
        }) { Text(stringResource(R.string.reader_reference_copy)) }
    }
    OutlinedTextField(
        value = input, onValueChange = { input = it.take(60); notice = null },
        label = { Text(label) }, placeholder = { Text("Q1-…-1-1") },
        singleLine = true, modifier = Modifier.fillMaxWidth(),
    )
    TextButton(onClick = {
        val reference = ReaderReference.parse(input)
        notice = when {
            reference == null -> R.string.reader_reference_invalid
            reference.edition != edition -> R.string.reader_reference_other
            !open(reference) -> R.string.reader_reference_invalid
            else -> null
        }
    }, enabled = input.isNotBlank()) { Text(stringResource(R.string.reader_reference_open)) }
    notice?.let { StatusText(stringResource(it), color = LocalContentColor.current) }
}
