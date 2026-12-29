package io.theficos.ereader.ui.library

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.pluralStringResource
import io.theficos.ereader.data.library.convert.Conversion
import io.theficos.ereader.ui.convert.ConversionsViewModel
import io.theficos.ereader.ui.convert.ConversionCard
import io.theficos.ereader.ui.convert.inReadingQueue
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.sideload.SideloadImporter
import io.theficos.ereader.sideload.SideloadResult
import io.theficos.ereader.sideload.messageRes
import io.theficos.ereader.sideload.queueImportTypes
import io.theficos.ereader.ui.components.LabeledCheckbox
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.theficos.ereader.core.metadata.OfflineChapter
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.di.AppContainer
import io.theficos.ereader.di.readerMemoryKey
import io.theficos.quire.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LocalRecap(container: AppContainer, book: Document, onClose: () -> Unit) {
    val account by container.credentialStore.accountFlow.collectAsState()
    val key = book.identity.contentHash
    val owner = remember { container.highlightRepository.ownerScope }
    val initial = remember { account }
    if (key == null || initial != account || container.highlightRepository.ownerScope != owner) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    var details by remember(key, owner) { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(key, owner) {
        val position = container.progressRepository.get(book.id)?.locator.orEmpty()
        val pause = container.memoryBookmarkDao.observe(key, account.readerMemoryKey()).first()
        val highlights = container.highlightRepository.observe(book.identity).first()
        val recap = withContext(Dispatchers.IO) { verifiedRecap(book, position, pause, highlights) }
        if (container.highlightRepository.ownerScope == owner) details = recap
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(book.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (details == null) CircularProgressIndicator()
                else if (details.isNullOrEmpty()) Text(stringResource(R.string.plan_empty_recap))
                else details.orEmpty().forEach { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.common_back)) } },
    )
}

@Composable
internal fun ReadingPlanScreen(
    owner: String, books: List<Document>, locator: suspend (Long) -> String?,
    queueStore: QueueStore, sideloadImporter: SideloadImporter,
    onSearchCatalog: (String) -> Unit, onInsights: () -> Unit,
    onOpen: (Long) -> Unit, onBack: (() -> Unit)? = null, onSourceBook: (Long) -> Unit,
    conversions: ConversionsViewModel? = null, onHistory: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (queueStore.owner != owner) return
    val plan by queueStore.plan.collectAsState()
    val queue by queueStore.state.collectAsState()
    val list = rememberLazyListState()
    val pdfs = conversions?.conversions?.collectAsState()?.value
    val jobs = remember(pdfs) { pdfs.orEmpty().filter(Conversion::inReadingQueue) }
    var collections by rememberSaveable(owner) { mutableStateOf(false) }
    var exporting by rememberSaveable(owner) { mutableStateOf(false) }
    val editions = remember(books) { books.mapNotNull { b -> b.identity.contentHash?.let { it to b } }.toMap() }
    var preview by remember { mutableStateOf<ReadingPlan?>(null) }
    var includeSearches by rememberSaveable(owner) { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val results = remember { mutableStateMapOf<String, OfflineChapter>() }
    var status by remember { mutableStateOf<Int?>(null) }
    var target by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var imported by rememberSaveable(owner) { mutableStateOf<Long?>(null) }
    var importing by remember { mutableStateOf(false) }
    var importError by rememberSaveable(owner) { mutableStateOf<Int?>(null) }
    val pickBook = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) target = null
        else if (target != null) scope.launch {
            importing = true
            try {
                val result = sideloadImporter.import(uri)
                if (sideloadImporter.matchQueue(result, queueStore, target)) {
                    target = null
                    return@launch
                }
                imported = when (result) {
                    is SideloadResult.Imported -> result.documentId
                    is SideloadResult.AlreadyImported -> result.documentId
                    is SideloadResult.Failed -> {
                        importError = result.reason.messageRes
                        null
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { importError = R.string.common_couldn_t_read_the_file }
            finally { importing = false }
        }
    }
    fun clearImport() {
        target = null
        imported = null
        importError = null
    }
    val pending = queue.items.firstOrNull { it.id == target }
    val selected = books.firstOrNull { it.id == imported }
    if (pending != null && selected != null) {
        if (pending.hash != null) {
            // A portable list identifies an exact edition. Never replace that key with another EPUB.
            LaunchedEffect(pending, selected) {
                if (pending.hash == selected.identity.contentHash) clearImport() else importError = R.string.queue_ui_mismatch
            }
        } else {
            AlertDialog(
                onDismissRequest = { clearImport() },
                title = { Text(stringResource(R.string.queue_ui_match, selected.title, pending.title)) },
                confirmButton = {
                    TextButton(onClick = { queueStore.ready(pending.id, selected); clearImport() }) {
                        Text(stringResource(R.string.queue_ui_use))
                    }
                },
                dismissButton = { TextButton(onClick = { clearImport() }) { Text(stringResource(R.string.common_cancel)) } },
            )
        }
    }
    importError?.let { message ->
        AlertDialog(
            onDismissRequest = { clearImport() },
            text = { Text(stringResource(message)) },
            confirmButton = { TextButton(onClick = { clearImport() }) { Text(stringResource(R.string.common_back)) } },
        )
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            status = null
            preview = null
            try {
                preview = withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { reader ->
                        val raw = StringBuilder()
                        val buffer = CharArray(8192)
                        while (true) {
                            val n = reader.read(buffer)
                            if (n < 0) break
                            require(raw.length + n <= 2_000_000)
                            raw.append(buffer, 0, n)
                        }
                        ReadingPlan.decode(raw.toString())
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = R.string.plan_failed }
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val value = plan.encode(includeSearches)
            status = try {
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(value) }
                }
                R.string.common_saved
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { R.string.plan_failed }
        }
    }
    val snackbar = remember { SnackbarHostState() }
    fun remove(id: String) {
        val items = queueStore.state.value.items
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return
        queueStore.remove(id)
        scope.launch {
            // Each removal has its own Undo: one still on screen would hold the next one back.
            snackbar.currentSnackbarData?.dismiss()
            val undo = snackbar.showSnackbar(
                context.getString(R.string.queue_removed), context.getString(R.string.common_undo),
                duration = SnackbarDuration.Long,
            )
            if (undo == SnackbarResult.ActionPerformed) queueStore.restore(items[index], index)
        }
    }
    fun checkQueue() {
        scope.launch {
            checking = true
            try {
                results.clear()
                for (id in plan.queue) {
                    val book = editions[id]
                    results[id] = if (book == null) OfflineChapter.MISSING else withContext(Dispatchers.IO) {
                        checkBook(book, locator(book.id))
                    }
                }
            } finally { checking = false }
        }
    }
    preview?.let { candidate ->
        val ids = (candidate.queue + candidate.collections.values.flatten()).distinct()
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(stringResource(R.string.plan_import)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.plan_merge, ids.size, ids.count { it !in editions }))
                    if (candidate.collections.isNotEmpty()) Text(candidate.collections.keys.joinToString(", "))
                    if (candidate.searches.isNotEmpty()) Text(stringResource(R.string.plan_import_searches, candidate.searches.size))
                }
            },
            confirmButton = {
                TextButton(onClick = { queueStore.merge(candidate, books); preview = null }) {
                    Text(stringResource(R.string.plan_confirm))
                }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    if (exporting) {
        AlertDialog(
            onDismissRequest = { exporting = false },
            title = { Text(stringResource(R.string.plan_export)) },
            text = {
                Column {
                    if (plan.searches.isNotEmpty()) {
                        LabeledCheckbox(stringResource(R.string.plan_searches, plan.searches.size), includeSearches) {
                            includeSearches = it
                        }
                    }
                    if (queue.items.any { it.hash == null }) Text(stringResource(R.string.queue_ui_export_hint))
                }
            },
            confirmButton = {
                TextButton(onClick = { exporting = false; create.launch("quinio-reading-lists.json") }) {
                    Text(stringResource(R.string.plan_export))
                }
            },
            dismissButton = { TextButton(onClick = { exporting = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    if (collections) {
        AlertDialog(
            onDismissRequest = { collections = false },
            title = { Text(stringResource(R.string.queue_catalog_collections)) },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    plan.collections.forEach { (name, keys) ->
                        item { Text(name, style = MaterialTheme.typography.titleMedium) }
                        items(keys) { id ->
                            val book = editions[id]
                            TextButton(enabled = book != null, onClick = {
                                collections = false
                                book?.let { onOpen(it.id) }
                            }) {
                                Text(book?.title ?: stringResource(R.string.plan_missing, id.take(10)))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { collections = false }) { Text(stringResource(R.string.common_back)) } },
        )
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "options") {
                val count = jobs.size + queue.items.size
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                        }
                    }
                    Text(
                        if (onBack != null) stringResource(R.string.queue_ui_title)
                        else pluralStringResource(R.plurals.queue_catalog_items, count, count),
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                    )
                    if (queue.paused) {
                        TextButton(onClick = { queueStore.setPaused(false) }) {
                            Text(stringResource(R.string.queue_catalog_resume))
                        }
                    }
                    QueueOptions(
                        paused = queue.paused, onPause = { queueStore.setPaused(!queue.paused) },
                        onHistory = onHistory.takeIf { conversions != null },
                        onCollections = { collections = true }, hasCollections = plan.collections.isNotEmpty(),
                        onImport = { open.launch(arrayOf("application/json", "text/plain")) },
                        onExport = {
                            includeSearches = false
                            if (plan.searches.isNotEmpty() || queue.items.any { it.hash == null }) exporting = true
                            else create.launch("quinio-reading-lists.json")
                        },
                        canCheck = plan.queue.isNotEmpty(), checking = checking, onCheck = ::checkQueue,
                    )
                }
                if (count == 0 && (conversions == null || pdfs != null)) {
                    Text(stringResource(R.string.queue_ui_hint), style = MaterialTheme.typography.bodyMedium)
                }
                if (importing || checking) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (results.isNotEmpty()) {
                    Text(stringResource(R.string.plan_check_hint), style = MaterialTheme.typography.bodySmall)
                }
                status?.let { Text(stringResource(it)) }
            }
            if (conversions != null) {
                items(jobs, key = { "pdf:${it.id}" }) { job -> ConversionCard(job, conversions, onOpen) }
            }
            items(queue.items, key = { "q:${it.id}" }) { item ->
                ReadingQueueRow(
                    item = item, book = item.hash?.let(editions::get), state = queue, store = queueStore,
                    result = item.hash?.let(results::get), onOpen = onOpen, onSearchCatalog = onSearchCatalog,
                    onImport = {
                        if (!importing) {
                            clearImport()
                            target = item.id
                            pickBook.launch(queueImportTypes())
                        }
                    },
                    onRemove = { remove(item.id) },
                    onInsights = onInsights, sourceBook = item.sourceHash?.let(editions::get), onSourceBook = onSourceBook,
                    onFirst = {
                        queueStore.first(item.id)
                        scope.launch { list.animateScrollToItem(if (jobs.isEmpty()) 0 else jobs.size + 1) }
                    },
                )
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun QueueOptions(
    paused: Boolean, onPause: () -> Unit,
    onHistory: (() -> Unit)?, hasCollections: Boolean, onCollections: () -> Unit,
    onImport: () -> Unit, onExport: () -> Unit,
    canCheck: Boolean, checking: Boolean, onCheck: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, stringResource(R.string.queue_ui_options))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (paused) R.string.queue_catalog_resume else R.string.queue_ui_pause)) },
                onClick = { open = false; onPause() },
            )
            if (canCheck) DropdownMenuItem(
                text = { Text(stringResource(R.string.plan_check)) },
                enabled = !checking, onClick = { open = false; onCheck() },
            )
            onHistory?.let { history ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.queue_catalog_history)) },
                    onClick = { open = false; history() },
                )
            }
            if (hasCollections) DropdownMenuItem(
                text = { Text(stringResource(R.string.queue_catalog_collections)) },
                onClick = { open = false; onCollections() },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.plan_import)) },
                enabled = !checking, onClick = { open = false; onImport() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.plan_export)) },
                onClick = { open = false; onExport() },
            )
        }
    }
}
