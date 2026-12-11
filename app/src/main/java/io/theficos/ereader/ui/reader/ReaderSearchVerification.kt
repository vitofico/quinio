package io.theficos.ereader.ui.reader

import io.theficos.ereader.reader.evaluateReaderJavascript
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator

/** Confirm a uniquely contextualized quote in the visible page, including matches over inline tags. */
internal suspend fun verifySearchTarget(nav: EpubNavigatorFragment, locator: Locator): Boolean =
    strictJavascriptTrue(evaluateReaderJavascript(nav, searchTargetScript(locator), locator.href.toString())?.value)

internal fun searchTargetScript(locator: Locator): String {
    val input = JSONObject().apply {
        put("quote", locator.text.highlight.orEmpty())
        put("before", locator.text.before.orEmpty())
        put("after", locator.text.after.orEmpty())
    }
    return """
      (() => {
        const input = $input;
        const normalize = value => value.replace(/\s+/gu, ' ');
        const quote = normalize(input.quote);
        if (!quote.trim()) return false;
        const nodes = [], offsets = [];
        let text = '', whitespace = false;
        const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
        for (let node = walker.nextNode(); node; node = walker.nextNode()) {
          if (node.parentElement.closest('script,style,noscript,head,[hidden]')) continue;
          for (let i = 0; i < node.length; i++) {
            const space = /\s/u.test(node.data[i]);
            if (space && whitespace) continue;
            text += space ? ' ' : node.data[i];
            nodes.push(node); offsets.push(i); whitespace = space;
          }
        }
        const before = normalize(input.before), after = normalize(input.after);
        let at = -1, match = null;
        while ((at = text.indexOf(quote, at + 1)) >= 0) {
          if (before && !text.slice(0, at).endsWith(before)) continue;
          if (after && !text.slice(at + quote.length).startsWith(after)) continue;
          if (match !== null) return false;
          match = at;
        }
        if (match === null) return false;
        const range = document.createRange(), end = match + quote.length - 1;
        range.setStart(nodes[match], offsets[match]); range.setEnd(nodes[end], offsets[end] + 1);
        return Array.from(range.getClientRects()).some(r => r.width > 0 && r.height > 0 &&
          r.right > 0 && r.left < innerWidth && r.bottom > 0 && r.top < innerHeight);
      })()
    """.trimIndent()
}
