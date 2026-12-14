package io.theficos.ereader.ui.library

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.queue.matchesRecommendation
import io.theficos.ereader.queue.QueueSource
import io.theficos.ereader.sideload.SideloadImporter
import io.theficos.ereader.sideload.SideloadResult
import io.theficos.ereader.sideload.messageRes
import io.theficos.ereader.sideload.queueImportTypes
import io.theficos.ereader.ui.components.SectionLabel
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
    onOpen: (Long) -> Unit, onBack: () -> Unit, onSourceBook: (Long) -> Unit,
    picks: List<io.theficos.ereader.taste.TastePick> = emptyList(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (queueStore.owner != owner) return
    val plan by queueStore.plan.collectAsState()
    val queue by queueStore.state.collectAsState()
    val list = rememberLazyListState()
    var options by rememberSaveable(owner) { mutableStateOf(false) }
    val editions = remember(books) { books.mapNotNull { b -> b.identity.contentHash?.let { it to b } }.toMap() }
    var preview by remember { mutableStateOf<ReadingPlan?>(null) }
    var includeSearches by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val results = remember { mutableStateMapOf<String, OfflineChapter>() }
    var status by remember { mutableStateOf<Int?>(null) }
    var query by rememberSaveable(owner, options) { mutableStateOf("") }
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
    val suggestions = remember(picks, queue.items) {
        picks.filterNot { pick ->
            queue.items.any { it.matchesRecommendation(pick.book.title, pick.book.author, pick.book.identity.contentHash) }
        }.take(3)
    }
    val actions = recommendationQueue(queueStore, books) {}
    val hashes = remember(plan.queue) { plan.queue.toSet() }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
                TextButton(onClick = { options = !options }) {
                    Text(stringResource(if (options) R.string.common_show_less else R.string.queue_ui_options))
                }
            }
            Text(stringResource(R.string.plan_title), style = MaterialTheme.typography.headlineSmall)
            if (queue.items.isEmpty() || options) {
                Text(stringResource(R.string.queue_ui_hint), style = MaterialTheme.typography.bodyMedium)
            }
            if (queue.paused && !options) {
                TextButton(onClick = { options = true }) { Text(stringResource(R.string.queue_ui_paused)) }
            }
            if (importing || checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (options && editions.isNotEmpty()) {
            item {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.queue_ui_library_search)) },
                )
            }
            val term = query.trim()
            if (term.isNotEmpty()) {
                val matches = editions.keys.filter { id ->
                    val book = editions.getValue(id)
                    id !in hashes && (book.title.contains(term, ignoreCase = true) ||
                        book.author?.contains(term, ignoreCase = true) == true)
                }
                if (matches.isEmpty()) item {
                    Text(stringResource(R.string.queue_ui_no_matches), style = MaterialTheme.typography.bodyMedium)
                }
                items(matches, key = { "library:$it" }) { id ->
                    val book = editions.getValue(id)
                    TextButton(enabled = !checking, onClick = {
                        queueStore.add(QueueItem(book.title, book.author, hash = id))
                        options = false
                    }) {
                        Text(stringResource(R.string.plan_append, book.title))
                    }
                }
            }
        }
        if (options) item {
            LabeledCheckbox(stringResource(R.string.queue_ui_pause), queue.paused, queueStore::setPaused)
            LabeledCheckbox(stringResource(R.string.queue_ui_wifi), queue.wifiOnly, queueStore::setWifiOnly)
            HorizontalDivider()
            TextButton(enabled = !checking, onClick = { open.launch(arrayOf("application/json", "text/plain")) }) {
                Text(stringResource(R.string.plan_import))
            }
            preview?.let { candidate ->
                val ids = (candidate.queue + candidate.collections.values.flatten()).distinct()
                Text(stringResource(R.string.plan_merge, ids.size, ids.count { it !in editions }))
                if (candidate.collections.isNotEmpty()) Text(candidate.collections.keys.joinToString(", "))
                if (candidate.searches.isNotEmpty()) Text(stringResource(R.string.plan_import_searches, candidate.searches.size))
                Button(enabled = !checking, onClick = { queueStore.merge(candidate, books); preview = null }) {
                    Text(stringResource(R.string.plan_confirm))
                }
                TextButton(onClick = { preview = null }) { Text(stringResource(R.string.common_cancel)) }
            }
            if (plan.searches.isNotEmpty()) {
                LabeledCheckbox(stringResource(R.string.plan_searches, plan.searches.size), includeSearches) {
                    includeSearches = it
                }
            }
            if (queue.items.any { it.hash == null }) Text(stringResource(R.string.queue_ui_export_hint))
            TextButton(onClick = { create.launch("quinio-reading-lists.json") }) { Text(stringResource(R.string.plan_export)) }
            status?.let { Text(stringResource(it)) }
            if (hashes.isNotEmpty()) {
                Text(stringResource(R.string.plan_hint), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.plan_check_hint))
                Button(enabled = !checking, onClick = { checkQueue() }) { Text(stringResource(R.string.plan_check)) }
            }
            HorizontalDivider()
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
                onInsights = onInsights, sourceBook = item.sourceHash?.let(editions::get), onSourceBook = onSourceBook,
                onFirst = {
                    queueStore.first(item.id)
                    scope.launch { list.animateScrollToItem(0) }
                },
            )
        }
        if (suggestions.isNotEmpty() && query.isBlank()) {
            item { SectionLabel(stringResource(R.string.taste_picks_header), Modifier.padding(vertical = 8.dp)) }
            items(suggestions) { pick ->
                val reason = stringResource(
                    if (pick.sameAuthor) R.string.taste_pick_author else R.string.taste_pick_subject,
                    pick.basedOn.title,
                )
                OutlinedCard(onClick = { onSourceBook(pick.book.id) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(pick.book.title, style = MaterialTheme.typography.titleMedium)
                        pick.book.author?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        Text(reason, style = MaterialTheme.typography.bodySmall)
                        RecommendationQueueButton(
                            Recommendation(pick.book.title, pick.book.author, QueueSource.BOOK_INSIGHTS,
                                reason, pick.book, pick.basedOn.identity.contentHash), actions,
                        )
                    }
                }
            }
        }
        plan.collections.forEach { (name, keys) ->
            item { Text(name, style = MaterialTheme.typography.titleLarge) }
            items(keys) { id ->
                val book = editions[id]
                TextButton(enabled = book != null, onClick = { book?.let { onOpen(it.id) } }) {
                    Text(book?.title ?: stringResource(R.string.plan_missing, id.take(10)))
                }
            }
        }
    }
}
