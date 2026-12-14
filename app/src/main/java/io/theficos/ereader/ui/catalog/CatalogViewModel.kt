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
import io.theficos.ereader.data.opds.cleartextBlockedMessage
import io.theficos.ereader.ui.UiText
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import java.io.File
import java.util.ArrayDeque
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
        if (_state.value == CatalogUiState.Loading) _state.value = CatalogUiState.Idle
    }

    private val _state = MutableStateFlow<CatalogUiState>(CatalogUiState.Idle)
    val state: StateFlow<CatalogUiState> = _state.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    val sort: StateFlow<CatalogSort> = catalogPreferencesStore.flow

    fun setSort(next: CatalogSort) = catalogPreferencesStore.update(next)

    private val backStack = ArrayDeque<Pair<String, OpdsFeed>>()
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
        _state.value = CatalogUiState.Loading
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
            result.onSuccess { feed ->
                    _state.value = CatalogUiState.Loaded(current.url, feed, canGoBack = backStack.isNotEmpty())
                }
                .onFailure { fail(it, current.url, current, uiText(R.string.common_fetch_failed)) }
            _isRefreshing.value = false
        }
    }

    fun load(url: String) {
        failedSearch = null
        val current = _state.value as? CatalogUiState.Loaded
        _isRefreshing.value = false
        _state.value = CatalogUiState.Loading
        val catalog = credentialStore.catalogAccount()
        request?.cancel()
        request = viewModelScope.launch {
            val result = runCatching { client.fetch(url) }
            if (!isActive || catalog != credentialStore.catalogAccount()) return@launch
            result.onSuccess { feed ->
                    if (current != null) backStack.push(current.url to current.feed)
                    _state.value = CatalogUiState.Loaded(url, feed, canGoBack = backStack.isNotEmpty())
                }
                .onFailure { fail(it, url, current, uiText(R.string.common_fetch_failed)) }
        }
    }

    fun back(): Boolean {
        val (url, feed) = backStack.pollFirst() ?: return false
        // Refresh leaves the current page navigable while its response is in flight.
        request?.cancel()
        _isRefreshing.value = false
        failedSearch = null
        _state.value = CatalogUiState.Loaded(url, feed, canGoBack = backStack.isNotEmpty())
        return true
    }

    fun retry() {
        val failed = _state.value as? CatalogUiState.Error ?: return
        failedSearch?.let { (parent, query) ->
            search(parent, query, retainParent = false)
            return
        }
        failed.url?.let(::load) ?: loadRoot()
    }

    private fun fail(t: Throwable, url: String, previous: CatalogUiState.Loaded?, fallback: UiText) {
        if (previous != null) backStack.push(previous.url to previous.feed)
        _state.value = CatalogUiState.Error(describeFailure(t, fallback), url, backStack.isNotEmpty())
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
            search(current, query, retainParent = true)
        }
    }

    private fun search(current: CatalogUiState.Loaded, query: String, retainParent: Boolean) {
        val link = current.feed.searchLink ?: return
        if (query.isBlank()) return
        _isRefreshing.value = false
        _state.value = CatalogUiState.Loading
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
                if (retainParent) backStack.push(current.url to current.feed)
                _state.value = CatalogUiState.Loaded(resolved, feed, canGoBack = backStack.isNotEmpty())
            }.onFailure {
                failedSearch = current to query
                fail(it, retryUrl, current.takeIf { retainParent }, uiText(R.string.common_search_failed))
            }
        }
    }

    /**
     * Failure copy for the catalog screen.
     *
     * Exception text is the fallback, not the answer: the one failure a user can
     * act on themselves is the platform refusing an `http://` request, and its
     * raw form ("CLEARTEXT communication to … not permitted by network security
     * policy") reads like a crash report (issue #101).
     */
    private fun describeFailure(t: Throwable, fallback: UiText): UiText =
        if (cleartextBlockedMessage(t) != null) uiText(R.string.error_cleartext_blocked)
        else t.message?.let(UiText::Dynamic) ?: fallback
}

sealed interface CatalogUiState {
    data object Idle : CatalogUiState
    data object Loading : CatalogUiState
    data class Error(val message: UiText, val url: String? = null, val canGoBack: Boolean = false) : CatalogUiState
    data class Loaded(
        val url: String,
        val feed: OpdsFeed,
        val canGoBack: Boolean = false,
    ) : CatalogUiState
}
