package io.theficos.ereader.ui.library

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.theficos.ereader.queue.*
import io.theficos.quire.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun EbooksLookup(
    item: QueueItem,
    country: String,
    onOpened: (List<String>) -> Unit,
    search: suspend (String, String?, String) -> List<EbooksOffer> = ::searchEbooks,
) = key(item.id, storeQuery(item), country) {
    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current
    var loading by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<EbooksOffer>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var openFailed by remember { mutableStateOf(false) }

    if (results == null) {
        TextButton(
            enabled = !loading,
            onClick = {
                loading = true
                failed = false
                scope.launch {
                    try {
                        results = search(item.title, item.author, country)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        loading = false
                    }
                }
            },
        ) { Text(stringResource(R.string.ebooks_check)) }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (failed) Text(stringResource(R.string.ebooks_failed), color = MaterialTheme.colorScheme.error)
    if (results?.isEmpty() == true) Text(stringResource(R.string.ebooks_empty))
    results?.forEach { offer ->
        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                openFailed = try {
                    browser.openUri(offer.url)
                    onOpened(offer.isbns)
                    false
                } catch (_: ActivityNotFoundException) { true }
                catch (_: IllegalArgumentException) { true }
                catch (_: SecurityException) { true }
            },
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(offer.title, style = MaterialTheme.typography.titleSmall)
                offer.author?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                offer.price?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                val hint = when (offer.protection) {
                    OfferProtection.RESTRICTED -> R.string.ebooks_restricted
                    OfferProtection.UNKNOWN -> R.string.book_stores_unknown
                    OfferProtection.WATERMARK -> R.string.ebooks_mark
                    OfferProtection.FREE -> R.string.ebooks_free
                }
                Text(
                    stringResource(hint), style = MaterialTheme.typography.labelLarge,
                    color = if (offer.protection == OfferProtection.RESTRICTED) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
    if (openFailed) Text(stringResource(R.string.book_stores_browser), color = MaterialTheme.colorScheme.error)
}
