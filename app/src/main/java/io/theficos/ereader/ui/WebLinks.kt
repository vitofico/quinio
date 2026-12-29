package io.theficos.ereader.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import io.theficos.quire.R

/** An address a browser opens, never another scheme a server might send. */
internal fun isWebLink(url: String): Boolean =
    url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

/** Opens [url] in a browser. False when it is no web address, or no app may open it. */
internal fun UriHandler.openWebLink(url: String): Boolean = isWebLink(url) && try {
    openUri(url)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: IllegalArgumentException) {
    false
} catch (_: SecurityException) {
    false
}

/** Opens a web link, or says why nothing happened. */
@Composable
internal fun rememberWebLinkOpener(): (String) -> Unit {
    val browser = LocalUriHandler.current
    val context = LocalContext.current
    return remember(browser, context) {
        { url ->
            if (!browser.openWebLink(url)) Toast.makeText(context, R.string.error_open_link, Toast.LENGTH_LONG).show()
        }
    }
}

/** [label] as a link that a keyboard and a screen reader can reach. */
internal fun AnnotatedString.Builder.appendWebLink(label: String, url: String, open: (String) -> Unit) {
    val styles = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
    withLink(LinkAnnotation.Url(url, styles) { open(url) }) { append(label) }
}
