package io.theficos.ereader.ui.library

import android.content.Context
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
import kotlinx.serialization.json.*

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
    onOpen: (Long) -> Unit, onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { context.getSharedPreferences("reading_plans", Context.MODE_PRIVATE) }
    val editions = remember(books) { books.mapNotNull { b -> b.identity.contentHash?.let { it to b } }.toMap() }
    var plan by remember(owner) { mutableStateOf(store.getString(owner, null)?.let(ReadingPlan::decode) ?: ReadingPlan()) }
    var preview by remember { mutableStateOf<ReadingPlan?>(null) }
    var includeSearches by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val results = remember { mutableStateMapOf<String, OfflineChapter>() }
    var status by remember { mutableStateOf<Int?>(null) }
    var query by remember { mutableStateOf("") }
    fun save(next: ReadingPlan) {
        store.edit().putString(owner, next.encode(includeSearches = true)).apply()
        plan = next
        results.clear()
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
    val queue = remember(plan.queue) { plan.queue.toSet() }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TextButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
            Text(stringResource(R.string.plan_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.plan_hint), style = MaterialTheme.typography.bodyMedium)
            TextButton(enabled = !checking, onClick = { open.launch(arrayOf("application/json", "text/plain")) }) {
                Text(stringResource(R.string.plan_import))
            }
            preview?.let { candidate ->
                val ids = (candidate.queue + candidate.collections.values.flatten()).distinct()
                Text(stringResource(R.string.plan_merge, ids.size, ids.count { it !in editions }))
                Text(candidate.collections.keys.joinToString(", "))
                if (candidate.searches.isNotEmpty()) Text(stringResource(R.string.plan_import_searches, candidate.searches.size))
                Button(enabled = !checking, onClick = { save(plan.merge(candidate)); preview = null }) {
                    Text(stringResource(R.string.plan_confirm))
                }
                TextButton(onClick = { preview = null }) { Text(stringResource(R.string.common_cancel)) }
            }
            if (plan.searches.isNotEmpty()) {
                LabeledCheckbox(stringResource(R.string.plan_searches, plan.searches.size), includeSearches) {
                    includeSearches = it
                }
            }
            TextButton(onClick = { create.launch("quinio-reading-lists.json") }) { Text(stringResource(R.string.plan_export)) }
            status?.let { Text(stringResource(it)) }
            if (queue.isNotEmpty()) {
                Text(stringResource(R.string.plan_check_hint))
                Button(enabled = !checking, onClick = { checkQueue() }) { Text(stringResource(R.string.plan_check)) }
            }
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        items(plan.queue, key = { "q:$it" }) { id ->
            val book = editions[id]
            Column {
                TextButton(enabled = book != null, onClick = { book?.let { onOpen(it.id) } }) {
                    Text(book?.title ?: stringResource(R.string.plan_missing, id.take(10)))
                }
                results[id]?.let { result ->
                    Text(stringResource(when (result) {
                        OfflineChapter.READY -> R.string.plan_ready
                        OfflineChapter.MISSING -> R.string.plan_need_file
                        OfflineChapter.POSITION -> R.string.plan_position
                        OfflineChapter.DAMAGED -> R.string.plan_damaged
                        OfflineChapter.PARTIAL -> R.string.plan_partial
                    }))
                }
                Row {
                    if (id != plan.queue.first()) TextButton(enabled = !checking,
                        onClick = { save(plan.copy(queue = listOf(id) + (plan.queue - id))) }) {
                        Text(stringResource(R.string.plan_first))
                    }
                    TextButton(enabled = !checking, onClick = { save(plan.copy(queue = plan.queue - id)) }) {
                        Text(stringResource(R.string.plan_remove))
                    }
                }
                HorizontalDivider()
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
        item {
            OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.common_search)) })
        }
        items(editions.keys.filter { it !in queue && editions.getValue(it).title.contains(query, ignoreCase = true) }) { id ->
            TextButton(enabled = !checking, onClick = { save(plan.copy(queue = plan.queue + id)) }) {
                Text(stringResource(R.string.plan_append, editions.getValue(id).title))
            }
        }
    }
}
