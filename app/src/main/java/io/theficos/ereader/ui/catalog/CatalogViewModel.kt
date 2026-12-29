package io.theficos.ereader.ui.catalog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.theficos.ereader.auth.CalibreCredentialStore
import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.data.ai.BookDetails
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.opds.OpdsClient
import io.theficos.ereader.data.opds.OpdsFeed
import io.theficos.ereader.data.opds.OpdsPublication
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.QueueSource
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.queue.queueEdition
import io.theficos.ereader.ui.UiText
import io.theficos.ereader.ui.failureMessage
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import java.io.File
import java.util.ArrayDeque
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class CatalogViewModel(
    private val client: OpdsClient,
    private val docs: DocumentRepository,
    private val credentialStore: CalibreCredentialStore,
    internal val catalogPreferencesStore: CatalogPreferencesStore,
    /** Fetch the Quinio account's catalog list, so a catalog added on another device shows up here. */
    private val pullCatalogs: suspend () -> Unit = {},
    /** Found and tidied details by library book id; only their covers show here. */
    private val shownDetails: Flow<Map<Long, BookDetails>> = flowOf(emptyMap()),
    private val openCatalogs: List<OpenCatalog> = emptyList(),
) : ViewModel() {

    /** Every saved catalog, for the switcher. */
    val catalogs: StateFlow<List<SavedCatalog>> = credentialStore.catalogs

    /** The catalog being browsed. */
    val activeCatalog: StateFlow<SavedCatalog?> = credentialStore.activeCatalog

    fun selectCatalog(id: String) = credentialStore.setActiveCatalog(id)

    private var observation: Job? = null
    private var request: Job? = null
    private var lastCatalog: SavedCatalog? = null
    private var lastOwner: String? = null

    /** Only the OPDS pane observes and fetches feeds. Preserve its back stack on a short detour. */
    fun onOpened(owner: String? = null, restoreSelection: Boolean = false) {
        if (observation?.isActive == true) return
        if (owner != null && restoreSelection) {
            catalogPreferencesStore.catalogId(owner)?.takeIf { it != activeCatalog.value?.id }?.let(::selectCatalog)
        }
        observation = viewModelScope.launch {
            launch { pullCatalogs() }
            activeCatalog.collect { active ->
                if (owner != null && active != null) catalogPreferencesStore.saveCatalogId(owner, active.id)
                if (lastOwner != owner || lastCatalog?.id != active?.id ||
                    lastCatalog?.catalog != active?.catalog || _state.value == CatalogUiState.Idle
                ) {
                    lastOwner = owner
                    lastCatalog = active
                    loadRoot()
                }
            }
        }
    }

    fun onClosed() {
        observation?.cancel()
        request?.cancel()
        _isRefreshing.value = false
        if (_state.value is CatalogUiState.Loading && !back()) _state.value = CatalogUiState.Idle
    }

    private val _state = MutableStateFlow<CatalogUiState>(CatalogUiState.Idle)
    val state: StateFlow<CatalogUiState> = _state.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    val sort: StateFlow<CatalogSort> = catalogPreferencesStore.flow

    fun setSort(next: CatalogSort) = catalogPreferencesStore.update(next)

    /** A failed refresh, told once while the page stays on screen. */
    private val _messages = Channel<UiText>(Channel.CONFLATED)
    val messages: Flow<UiText> = _messages.receiveAsFlow()

    private val backStack = ArrayDeque<CatalogUiState.Loaded>()
    private var visits = 0
    private var failedSearch: Pair<CatalogUiState.Loaded, String>? = null

    val downloadedHashes: StateFlow<Map<String, String>> = docs.observeLibrary()
        .map { list ->
            list.mapNotNull { doc ->
                if (!File(doc.localPath).isFile) null
                else doc.identity.contentHash?.let { doc.downloadUrl to it }
            }.toMap()
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    internal fun enqueue(catalog: SavedCatalog, pub: OpdsPublication, store: QueueStore) {
        val current = _state.value as? CatalogUiState.Loaded ?: return
        if (catalog != activeCatalog.value || catalog.catalog == null || pub !in current.feed.publications) return
        val hash = downloadedHashes.value[pub.epubDownloadHref]
        store.add(QueueItem(
            title = pub.title,
            author = pub.author,
            source = QueueSource.CATALOG,
            hash = hash,
            edition = if (hash == null) queueEdition(catalog, pub) else null,
        ))
    }

    /** The found details of each downloaded book with a found cover and none of its own, by download address; only the cover shows. */
    val storedCovers: StateFlow<Map<String, BookDetails>> = docs.observeLibrary()
        .combine(shownDetails) { list, details ->
            list.mapNotNull { doc ->
                details[doc.id]?.takeIf { doc.coverPath == null && it.coverPath != null }?.let { doc.downloadUrl to it }
            }.toMap()
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    fun loadRoot() {
        request?.cancel()
        val active = credentialStore.activeCatalog.value
        val account = active?.catalog
        backStack.clear()
        failedSearch = null
        _isRefreshing.value = false
        if (account == null || account.baseUrl.isBlank()) {
            // A catalog the account lists but whose login this device can't read yet.
            _state.value = CatalogUiState.Error(
                if (active != null) uiText(R.string.catalog_needs_login, active.name)
                else uiText(R.string.quire_account_catalog_missing),
            )
            return
        }
        _state.value = CatalogUiState.Loading()
        // A saved catalog's address is the complete feed URL (Kavita's is `/api/opds/{api-key}`),
        // so it is used exactly as entered. Appending to it is what issue #101 was filed about.
        load(account.baseUrl)
    }

    fun refresh() {
        failedSearch = null
        val current = _state.value as? CatalogUiState.Loaded ?: return loadRoot()
        _isRefreshing.value = true
        val catalog = credentialStore.catalogAccount()
        request?.cancel()
        request = viewModelScope.launch {
            val result = runCatching { client.fetch(current.url) }
            if (!isActive || catalog != credentialStore.catalogAccount()) return@launch
            result.onSuccess { feed -> _state.value = current.copy(feed = feed) }
                .onFailure { _messages.trySend(failureMessage(it)) }
            _isRefreshing.value = false
        }
    }

    fun load(url: String) {
        failedSearch = null
        // The next page of a search still answers the same words, also when it is asked for again after a failure.
        val query = (_state.value as? CatalogUiState.Loaded ?: backStack.peekFirst())
            ?.takeIf { url == it.feed.nextHref || url == it.feed.previousHref }?.query.orEmpty()
        startLoading()
        val catalog = credentialStore.catalogAccount()
        request?.cancel()
        request = viewModelScope.launch {
            val result = runCatching { client.fetch(url) }
            if (!isActive || catalog != credentialStore.catalogAccount()) return@launch
            result.onSuccess { show(url, it, query) }.onFailure { fail(it, url) }
        }
    }

    /** The page being left goes on the back stack now, so Back can stop the request and return to it. */
    private fun startLoading() {
        (_state.value as? CatalogUiState.Loaded)?.let(backStack::push)
        _isRefreshing.value = false
        _state.value = CatalogUiState.Loading(canGoBack = backStack.isNotEmpty())
    }

    private fun show(url: String, feed: OpdsFeed, query: String) {
        _state.value = CatalogUiState.Loaded(url, feed, backStack.isNotEmpty(), query, visit = ++visits)
    }

    fun back(): Boolean {
        val page = backStack.pollFirst() ?: return false
        // Stops a page still loading, and a refresh, which leaves its page navigable.
        request?.cancel()
        _isRefreshing.value = false
        failedSearch = null
        _state.value = page
        return true
    }

    fun retry() {
        val failed = _state.value as? CatalogUiState.Error ?: return
        failedSearch?.let { (parent, query) ->
            search(parent, query)
            return
        }
        failed.url?.let(::load) ?: loadRoot()
    }

    private fun fail(t: Throwable, url: String) {
        _state.value = CatalogUiState.Error(failureMessage(t), url, backStack.isNotEmpty())
    }

    internal fun languageFilter(feedUrl: String): CatalogLanguageFilter? =
        credentialStore.catalogAccount()?.baseUrl?.let { openCatalogs.languageFilter(it, feedUrl) }

    fun search(query: String) {
        val current = _state.value as? CatalogUiState.Loaded ?: return
        if (query.isBlank()) return
        val filter = languageFilter(current.url)
        if (filter != null) {
            load(filter.destination(filter.selected, query))
        } else {
            search(current, query)
        }
    }

    private fun search(current: CatalogUiState.Loaded, query: String) {
        val link = current.feed.searchLink ?: return
        if (query.isBlank()) return
        startLoading()
        val catalog = credentialStore.catalogAccount()
        request?.cancel()
        request = viewModelScope.launch {
            var retryUrl = current.url
            val result = runCatching {
                val resolved = client.resolveSearchUrl(link, query.trim())
                retryUrl = resolved
                client.fetch(resolved) to resolved
            }
            if (!isActive || catalog != credentialStore.catalogAccount()) return@launch
            result.onSuccess { (feed, resolved) ->
                failedSearch = null
                show(resolved, feed, query.trim())
            }.onFailure {
                failedSearch = current to query
                fail(it, retryUrl)
            }
        }
    }
}

sealed interface CatalogUiState {
    data object Idle : CatalogUiState
    data class Loading(val canGoBack: Boolean = false) : CatalogUiState
    data class Error(val message: UiText, val url: String? = null, val canGoBack: Boolean = false) : CatalogUiState
    data class Loaded(
        val url: String,
        val feed: OpdsFeed,
        val canGoBack: Boolean = false,
        /** The words searched for, when this page answers a search. */
        val query: String = "",
        /** Tells a page opened again from the same page on the back stack. */
        val visit: Int = 0,
    ) : CatalogUiState
}
