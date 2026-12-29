package io.theficos.ereader.ui.reader

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.theficos.ereader.ui.copyText
import io.theficos.ereader.ui.isBookLink
import io.theficos.ereader.ui.openBookLink
import io.theficos.quire.R

/** A link that leaves the book. Its address is shown first, because the book's text can say anything. */
@Composable
internal fun BookLinkDialog(url: String, onDismiss: () -> Unit, onMessage: (Int) -> Unit) {
    if (!isBookLink(url)) return
    val browser = LocalUriHandler.current
    val context = LocalContext.current
    val title = stringResource(R.string.reader_link_title)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(url, maxLines = 8, overflow = TextOverflow.Ellipsis) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                if (!browser.openBookLink(url)) onMessage(R.string.reader_link_failed)
            }) { Text(stringResource(R.string.hosted_open)) }
        },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
                if (context.copyText(title, url)) onMessage(R.string.discuss_copied)
            }) { Text(stringResource(R.string.discuss_copy)) }
        },
    )
}
