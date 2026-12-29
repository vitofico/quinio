package io.theficos.ereader.data.opds

import androidx.core.text.HtmlCompat

/** A real tag, unlike the comparison in "1 < 2 and 3 > 2". */
private val htmlTag = Regex("<[a-zA-Z/!][^>]*>")
private val whitespaceRun = Regex("[\\s\\u00A0]+")

/** A feed's description as plain text: markup dropped, entities decoded once. Null when nothing is left. */
internal fun plainDescription(raw: String): String? {
    val text = raw.replace(htmlTag, " ")
    // Any '<' still here is text, which the decoder would otherwise read as markup.
    val decoded = if ('&' in text) HtmlCompat.fromHtml(text.replace("<", "&lt;"), HtmlCompat.FROM_HTML_MODE_LEGACY).toString() else text
    return decoded.replace(whitespaceRun, " ").trim().ifEmpty { null }
}
