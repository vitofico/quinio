package io.theficos.ereader.ui.hosted

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.theficos.ereader.data.library.hosted.HostedBook
import io.theficos.ereader.data.library.hosted.HostedBooksCapabilities
import io.theficos.ereader.data.library.hosted.HostedBooksException
import io.theficos.ereader.data.library.hosted.HostedBooksRepository
import io.theficos.ereader.ui.components.StatusText
import io.theficos.ereader.ui.components.loadingLabel
import io.theficos.quire.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Key this screen and its captured repository by account identity at the navigation boundary. */
@Composable
fun HostedBooksScreen(
    repository: HostedBooksRepository,
    titleFor: (String) -> String?,
    /** The library's books whose EPUB is on this device, by content hash. */
    onDevice: Map<String, Long>,
    onOpen: (Long) -> Unit,
    onBack: (() -> Unit)? = null,
) {
    var books by remember(repository) { mutableStateOf<List<HostedBook>>(emptyList()) }
    var capability by remember(repository) { mutableStateOf<HostedBooksCapabilities?>(null) }
    var cursor by remember(repository) { mutableStateOf<String?>(null) }
    var loading by remember(repository) { mutableStateOf(true) }
    var problem by remember(repository) { mutableStateOf<Int?>(null) }
    var download by remember(repository) { mutableStateOf<Job?>(null) }
    var downloading by remember(repository) { mutableStateOf<String?>(null) }
    var failed by remember(repository) { mutableStateOf(emptySet<String>()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    DisposableEffect(repository) { onDispose { download?.cancel() } }

    suspend fun load(next: Boolean) {
        loading = true
        problem = null
        failed = emptySet()
        try {
            if (!next) capability = repository.client.capabilities()
            val page = repository.client.page(if (next) cursor else null)
            books = ((if (next) books else emptyList()) + page.books).distinctBy { it.id }
            cursor = page.nextCursor
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { problem = if (error is HostedBooksException && error.status == 404)
            R.string.hosted_not_available else R.string.hosted_load_failed }
        finally { loading = false }
    }
    LaunchedEffect(repository) { load(false) }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onBack != null) OutlinedButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
                Text(stringResource(R.string.hosted_books_title), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.hosted_download_explanation))
                capability?.let {
                    Text(stringResource(R.string.hosted_quota, Formatter.formatShortFileSize(context, it.usedBytes),
                        Formatter.formatShortFileSize(context, it.allowanceBytes)))
                }
                problem?.let { StatusText(stringResource(it)) }
                if (loading) CircularProgressIndicator(Modifier.loadingLabel())
                OutlinedButton(enabled = !loading && downloading == null,
                    onClick = { scope.launch { load(false) } }) { Text(stringResource(R.string.hosted_refresh)) }
            }
        }
        items(books.filter { it.state == "ready" }, key = { it.id }) { book ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val local = onDevice[book.contentHash]
                Column(Modifier.weight(1f)) {
                    Text(book.title ?: titleFor(book.contentHash) ?: (stringResource(R.string.hosted_unnamed_book) + " · " + book.contentHash.take(8)))
                    if (local != null) {
                        Text(stringResource(R.string.hosted_on_device), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (book.id in failed) {
                        StatusText(stringResource(R.string.hosted_download_failed), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Button(enabled = capability != null && problem != R.string.hosted_not_available && downloading == null && !loading, onClick = {
                    downloading = book.id
                    failed -= book.id
                    download = scope.launch {
                        // For a book already here this only brings back its reading position, which must not keep it closed.
                        try { onOpen(repository.keep(book)) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { if (local != null) onOpen(local) else failed += book.id }
                        finally { downloading = null }
                    }
                }) {
                    Text(stringResource(when {
                        local != null -> R.string.hosted_open
                        downloading == book.id -> R.string.hosted_downloading
                        book.id in failed -> R.string.common_retry
                        else -> R.string.hosted_keep
                    }))
                }
            }
        }
        if (!loading && cursor != null) item {
            OutlinedButton(onClick = { scope.launch { load(true) } }, enabled = downloading == null) {
                Text(stringResource(R.string.hosted_more))
            }
        }
        if (!loading && cursor == null && books.none { it.state == "ready" } && problem == null) item {
            Text(stringResource(R.string.hosted_empty))
        }
    }
}
