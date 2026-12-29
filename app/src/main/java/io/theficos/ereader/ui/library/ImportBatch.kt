package io.theficos.ereader.ui.library

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.theficos.ereader.sideload.SideloadFailure
import io.theficos.ereader.sideload.SideloadImporter
import io.theficos.ereader.sideload.SideloadResult
import io.theficos.ereader.sideload.messageRes
import io.theficos.ereader.ui.components.StatusText
import io.theficos.ereader.ui.convert.isPdf
import io.theficos.quire.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ImportOutcome(val uri: Uri, val name: String, val result: SideloadResult?)

/** One open file at a time. Stop between files so an in-flight atomic import can finish. */
internal suspend fun runBatch(
    files: List<Uri>,
    stopped: () -> Boolean,
    process: suspend (Uri) -> ImportOutcome,
    accept: (ImportOutcome) -> Unit,
) {
    for (uri in files) {
        if (stopped()) break
        val row = try {
            process(uri)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ImportOutcome(uri, uri.lastPathSegment.orEmpty(), SideloadResult.Failed(SideloadFailure.UriUnreadable))
        }
        accept(row)
    }
}

internal fun remainingImports(files: List<Uri>, rows: Map<Uri, ImportOutcome>) =
    files.filter { uri ->
        val failure = (rows[uri]?.result as? SideloadResult.Failed)?.reason
        uri !in rows || failure in setOf(SideloadFailure.UriUnreadable, SideloadFailure.NoSpace, SideloadFailure.IoError)
    }

@Composable
internal fun ImportBatch(
    files: List<Uri>, importer: SideloadImporter, queue: io.theficos.ereader.queue.QueueStore, onPdf: ((Uri) -> Unit)?, close: () -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val rows = remember(files) { mutableStateMapOf<Uri, ImportOutcome>() }
    var attempt by remember(files) { mutableIntStateOf(0) }
    var stop by remember(files) { mutableStateOf(false) }
    var running by remember(files) { mutableStateOf(true) }
    var newest by remember(files) { mutableStateOf<Uri?>(null) }
    val list = rememberLazyListState()
    val shown = files.mapNotNull(rows::get)
    val remaining = remainingImports(files, rows)
    LaunchedEffect(files, attempt) {
        running = true
        stop = false
        runBatch(remaining, { stop }, { uri ->
            withContext(Dispatchers.IO) {
                val name = SideloadImporter.queryDisplayName(resolver, uri)
                val pdf = onPdf != null && isPdf(resolver.getType(uri), name)
                ImportOutcome(uri, name ?: uri.lastPathSegment.orEmpty(), if (pdf) null else
                    importer.import(uri, name).also { importer.matchQueue(it, queue) })
            }
        }) {
            rows[it.uri] = it
            newest = it.uri
        }
        running = false
        if (files.size == 1 && rows.values.singleOrNull()?.result == null && !stop) {
            onPdf?.invoke(files.single())
            close()
        }
    }
    LaunchedEffect(newest) {
        val row = shown.indexOfFirst { it.uri == newest }
        if (row >= 0) list.animateScrollToItem(row)
    }
    AlertDialog(
        onDismissRequest = { if (running) stop = true else close() },
        title = { Text(stringResource(R.string.batch_import)) },
        text = {
            Column {
                StatusText(stringResource(R.string.batch_progress, rows.size, files.size), color = LocalContentColor.current)
                if (rows.values.any { it.result == null }) Text(stringResource(R.string.batch_pdf))
                LazyColumn(Modifier.heightIn(max = 360.dp), state = list) {
                    items(shown, key = { it.uri.toString() }) { row ->
                        when (val result = row.result) {
                            null -> TextButton(enabled = !running, onClick = { onPdf?.invoke(row.uri) }) { Text(row.name) }
                            is SideloadResult.Imported -> Text(stringResource(R.string.common_imported, result.title))
                            is SideloadResult.AlreadyImported -> Text(stringResource(result.messageRes, result.title))
                            is SideloadResult.Failed -> Text(row.name + " · " + stringResource(result.reason.messageRes))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (running) stop = true else close() }) {
                Text(stringResource(if (running) R.string.common_cancel else R.string.batch_close))
            }
        },
        dismissButton = {
            if (!running && remaining.isNotEmpty()) {
                TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.common_retry)) }
            }
        },
    )
}
