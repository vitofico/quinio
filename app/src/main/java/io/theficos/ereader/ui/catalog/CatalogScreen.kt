package io.theficos.ereader.ui.catalog

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.data.ai.BookDetails
import io.theficos.ereader.data.opds.OpdsFacet
import io.theficos.ereader.data.opds.OpdsPublication
import io.theficos.ereader.queue.QueueStatus
import io.theficos.ereader.queue.QueueState
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.queue.queueCatalogKey
import io.theficos.ereader.ui.library.queueStatusText
import io.theficos.ereader.ui.bookdetail.coverNote
import io.theficos.ereader.ui.bookdetail.withNote
import io.theficos.ereader.ui.components.catalogCoverRequest
import io.theficos.ereader.ui.components.CoverImage
import io.theficos.ereader.ui.components.CoverInfoButton
import io.theficos.ereader.ui.components.SectionLabel
import io.theficos.ereader.ui.components.QuireCard
import io.theficos.ereader.ui.settings.CatalogsViewModel
import io.theficos.ereader.ui.components.QuireLoading
import io.theficos.quire.R
import java.text.Collator
import java.util.Locale

@Composable
internal fun CatalogQueueLink(state: QueueState, onPlan: () -> Unit) {
    val download = state.items.firstOrNull { it.status == QueueStatus.DOWNLOADING }
    TextButton(onClick = onPlan, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        val label = stringResource(R.string.queue_ui_title)
        Text(if (state.items.isEmpty()) label else "$label · ${state.items.size}", Modifier.weight(1f))
        if (download != null && !state.paused) {
            Text(queueStatusText(download, state), style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.weight(1f, fill = false))
        }
        Icon(Icons.Filled.ChevronRight, contentDescription = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CatalogScreen(
    viewModel: CatalogViewModel,
    /** Offers the open catalogs while the reader has none. */
    catalogsViewModel: CatalogsViewModel,
    contentPadding: PaddingValues,
    onShowDetails: (OpdsPublication) -> Unit = {},
    queueStore: QueueStore,
    onPlan: () -> Unit,
    initialSearch: String? = null,
    onSearchHandled: () -> Unit = {},
    onScan: () -> Unit = {},
) {
    val state by viewModel.state.collectAsState()
    val downloadedHashes by viewModel.downloadedHashes.collectAsState()
    val queue by queueStore.state.collectAsState()
    val storedCovers by viewModel.storedCovers.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val catalogs by viewModel.catalogs.collectAsState()
    val active by viewModel.activeCatalog.collectAsState()
    val catalog = active
    val current = state as? CatalogUiState.Loaded
    val searchable = current != null &&
        (current.feed.searchLink != null || viewModel.languageFilter(current.url) != null)
    LaunchedEffect(initialSearch, current?.url, searchable) {
        if (initialSearch != null && searchable) {
            viewModel.search(initialSearch)
            onSearchHandled()
        }
    }

    LaunchedEffect(Unit) { viewModel.onOpened() }

    val canGoBack = when (val s = state) {
        is CatalogUiState.Loaded -> s.canGoBack
        is CatalogUiState.Error -> s.canGoBack
        else -> false
    }
    BackHandler(enabled = canGoBack) { viewModel.back() }

    Column(modifier = Modifier.fillMaxSize().padding(contentPadding)) {
        CatalogQueueLink(queue, onPlan)
        // Above every state, so a catalog that fails to load can still be switched away from.
        if (catalogs.size > 1) {
            CatalogSwitcher(catalogs = catalogs, activeId = active?.id, onSelect = viewModel::selectCatalog)
        }
        if (initialSearch != null && current != null && !searchable) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.queue_catalog_no_search, initialSearch),
                    Modifier.weight(1f), maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = onSearchHandled) { Text(stringResource(R.string.common_cancel)) }
            }
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (catalogs.isEmpty()) {
                NoCatalog(catalogsViewModel)
            } else when (val s = state) {
                CatalogUiState.Idle -> {}
                CatalogUiState.Loading -> QuireLoading(Modifier.align(Alignment.Center))
                is CatalogUiState.Error -> CatalogError(
                    state = s,
                    onRetry = viewModel::retry,
                    onBack = { viewModel.back() },
                    modifier = Modifier.align(Alignment.Center),
                )
                is CatalogUiState.Loaded -> {
                    val sort by viewModel.sort.collectAsState()
                    PullToRefreshBox(
                        isRefreshing = isRefreshing,
                        onRefresh = { viewModel.refresh() },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Loaded(
                            state = s,
                            downloadedHashes = downloadedHashes,
                            queue = queue,
                            catalogKey = remember(catalog) { catalog?.let(::queueCatalogKey) },
                            onPlan = onPlan,
                            storedCovers = storedCovers,
                            sort = sort,
                            languageFilter = viewModel.languageFilter(s.url),
                            onSort = viewModel::setSort,
                            onNavigate = viewModel::load,
                            onBack = viewModel::back,
                            onSearch = viewModel::search,
                            onDownload = { pub -> if (catalog != null) viewModel.enqueue(catalog, pub, queueStore) },
                            onShowDetails = onShowDetails,
                        )
                    }
                }
            }

            // Scan a book: reachable from any catalog state. Overlaid as a FAB so
            // it survives Loading/Error states (the Loaded grid has no Scaffold
            // slot of its own).
            FloatingActionButton(
                onClick = onScan,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = stringResource(R.string.common_scan_a_book))
            }
        }
    }
}

/** A reader without a catalog yet: the free ones to start with, and where to add their own. */
@Composable
private fun NoCatalog(catalogsViewModel: CatalogsViewModel) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            // Clear of the scan button over the bottom corner.
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.open_catalogs_no_catalog),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        QuireCard(modifier = Modifier.fillMaxWidth()) { OpenCatalogsSection(catalogsViewModel) }
    }
}

/** One chip per saved catalog, in the list's order. Choosing one browses it from its root. */
@Composable
private fun CatalogSwitcher(catalogs: List<SavedCatalog>, activeId: String?, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        catalogs.forEach { catalog ->
            FilterChip(
                selected = catalog.id == activeId,
                onClick = { if (catalog.id != activeId) onSelect(catalog.id) },
                label = { Text(catalog.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = if (catalog.id == activeId) {
                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                } else null,
            )
        }
    }
}

@Composable
internal fun CatalogError(
    state: CatalogUiState.Error,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            state.message.asString(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onRetry) { Text(stringResource(R.string.common_retry)) }
        if (state.canGoBack) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun Loaded(
    state: CatalogUiState.Loaded,
    downloadedHashes: Map<String, String>,
    queue: QueueState,
    catalogKey: String?,
    onPlan: () -> Unit,
    storedCovers: Map<String, BookDetails>,
    sort: CatalogSort,
    languageFilter: CatalogLanguageFilter?,
    onSort: (CatalogSort) -> Unit,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    onSearch: (String) -> Unit,
    onDownload: (OpdsPublication) -> Unit,
    onShowDetails: (OpdsPublication) -> Unit,
) {
    val publications = remember(state.feed.publications, sort) {
        applyCatalogSort(state.feed.publications, sort)
    }

    val byUrl = remember(queue.items, catalogKey) {
        queue.items.mapNotNull { item ->
            item.edition?.takeIf { it.catalogKey == catalogKey }?.let { it.url to item }
        }.toMap()
    }
    val byHash = remember(queue.items) {
        queue.items.mapNotNull { item -> item.hash?.let { it to item } }.toMap()
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Header(
                title = state.feed.title.takeUnless { it.isBlank() } ?: stringResource(R.string.common_catalog),
                canGoBack = state.canGoBack,
                onBack = onBack,
            )
        }
        if (state.feed.searchLink != null || languageFilter != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                SearchField(onSearch = onSearch, initialQuery = languageFilter?.terms.orEmpty())
            }
        }
        if (state.feed.facets.isNotEmpty() || languageFilter != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                CatalogFilters(state.feed.facets, languageFilter, onNavigate)
            }
        }
        if (state.feed.navigation.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { SectionLabel(stringResource(R.string.common_sections)) }
            navigationItems(state, onNavigate)
        }
        if (publications.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                CatalogBooksHeader(
                    count = publications.size,
                    sort = sort,
                    onSort = onSort,
                )
            }
            itemsIndexed(publications, key = { _, p -> p.epubDownloadHref }) { _, pub ->
                val hash = downloadedHashes[pub.epubDownloadHref]
                val queued = byUrl[pub.epubDownloadHref] ?: hash?.let(byHash::get)
                Column(
                    modifier = Modifier.combinedClickable(
                        onClickLabel = stringResource(if (queued != null) R.string.queue_open
                            else if (hash != null) R.string.queue_add else R.string.common_download),
                        onClick = { if (queued != null) onPlan() else onDownload(pub) },
                        onLongClick = { onShowDetails(pub) },
                    ),
                ) {
                    Box {
                        val catalogCover = catalogCoverRequest(pub.coverUrl)
                        val found = storedCovers[pub.epubDownloadHref].takeIf { catalogCover == null }
                        CoverImage(
                            source = catalogCover ?: found?.coverPath,
                            title = pub.title,
                            author = pub.byline,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(2f / 3f),
                            contentDescription = withNote(pub.title, found?.let(::coverNote)),
                        )
                        when {
                            hash != null -> Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                            ) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = stringResource(R.string.common_downloaded),
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.align(Alignment.Center).size(14.dp),
                                )
                            }
                            queued == null -> Icon(
                                Icons.Default.FileDownload,
                                contentDescription = stringResource(R.string.common_download),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp)
                                    .size(20.dp),
                            )
                        }
                        // Visible info affordance — opens the catalog detail screen
                        // without competing with the cover-tap download target
                        // (positioned at TopStart while the download badge sits
                        // at TopEnd).
                        CoverInfoButton(
                            onClick = { onShowDetails(pub) },
                            contentDescription = stringResource(R.string.common_details),
                            modifier = Modifier.align(Alignment.TopStart),
                        )
                    }
                    Text(
                        text = pub.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    if (queued != null) {
                        Text(
                            text = queueStatusText(queued, queue),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    pub.group?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                    pub.byline?.let { author ->
                        Text(
                            text = author,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (publications.isEmpty() && state.feed.navigation.isEmpty() &&
            (languageFilter?.selected != null || state.feed.facets.any { it.active })
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.catalog_no_matching_books))
            }
        }
        if (state.feed.previousHref != null || state.feed.nextHref != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(modifier = Modifier.padding(bottom = 64.dp)) {
                    state.feed.previousHref?.let { href ->
                        TextButton(onClick = { onNavigate(href) }) { Text(stringResource(R.string.catalog_previous_page)) }
                    }
                    state.feed.nextHref?.let { href ->
                        TextButton(onClick = { onNavigate(href) }) { Text(stringResource(R.string.catalog_next_page)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogFilters(
    facets: List<OpdsFacet>,
    languageFilter: CatalogLanguageFilter?,
    onNavigate: (String) -> Unit,
) {
    val groups = facets.groupBy { it.group }
    val locale = LocalConfiguration.current.locales[0]
    val languageLabel = stringResource(R.string.common_language)
    val allLanguages = stringResource(R.string.catalog_all_languages)
    val languages = languageFilter?.let { filter ->
        val collator = Collator.getInstance(locale)
        filter.languages.map { code ->
            OpdsFacet(
                title = Locale.forLanguageTag(code).getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) },
                href = filter.destination(code),
                group = null,
                active = code == filter.selected,
            )
        }.sortedWith { first, second -> collator.compare(first.title, second.title) }
            .let { listOf(OpdsFacet(allLanguages, filter.destination(null), null, filter.selected == null)) + it }
    }

    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        languages?.let { CatalogFilterMenu(languageLabel, it, onNavigate) }
        groups.forEach { (group, options) ->
            CatalogFilterMenu(group ?: stringResource(R.string.catalog_filters), options, onNavigate)
        }
    }
}

@Composable
private fun CatalogFilterMenu(label: String, options: List<OpdsFacet>, onNavigate: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selected = options.firstOrNull { it.active }
    Box {
        FilterChip(
            selected = selected != null,
            onClick = { expanded = true },
            label = { Text(selected?.title ?: label) },
            leadingIcon = { Icon(Icons.Filled.FilterList, contentDescription = label, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.title) },
                    leadingIcon = if (option.active) { { Icon(Icons.Filled.Check, contentDescription = null) } } else null,
                    onClick = {
                        expanded = false
                        if (!option.active) onNavigate(option.href)
                    },
                )
            }
        }
    }
}

private val catalogSortLabels: List<Pair<CatalogSort, Int>> = listOf(
    CatalogSort.AUTHOR to R.string.common_author,
    CatalogSort.TITLE to R.string.common_title,
    CatalogSort.AS_SHOWN to R.string.common_as_shown,
)

@Composable
private fun CatalogBooksHeader(
    count: Int,
    sort: CatalogSort,
    onSort: (CatalogSort) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionLabel(stringResource(R.string.common_books, count), modifier = Modifier.weight(1f))
        var sortMenuOpen by rememberSaveable { mutableStateOf(false) }
        Box {
            IconButton(onClick = { sortMenuOpen = true }) {
                Icon(Icons.Filled.Sort, contentDescription = stringResource(R.string.common_sort))
            }
            DropdownMenu(
                expanded = sortMenuOpen,
                onDismissRequest = { sortMenuOpen = false },
            ) {
                catalogSortLabels.forEach { (key, label) ->
                    DropdownMenuItem(
                        text = { Text(stringResource(label)) },
                        leadingIcon = if (sort == key) {
                            { Icon(Icons.Filled.Check, contentDescription = null) }
                        } else null,
                        onClick = {
                            onSort(key)
                            sortMenuOpen = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun Header(
    title: String,
    canGoBack: Boolean,
    onBack: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        if (canGoBack) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.common_back),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.displaySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = if (canGoBack) 48.dp else 0.dp),
        )
    }
}

@Composable
private fun SearchField(onSearch: (String) -> Unit, initialQuery: String) {
    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text(stringResource(R.string.common_search_this_catalog)) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { query = "" }) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_clear))
                }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            if (query.isNotBlank()) onSearch(query)
        }),
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun LazyGridScope.navigationItems(
    state: CatalogUiState.Loaded,
    onNavigate: (String) -> Unit,
) {
    items(state.feed.navigation.size, span = { GridItemSpan(maxLineSpan) }) { idx ->
        val nav = state.feed.navigation[idx]
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigate(nav.href) }
                    .padding(vertical = 14.dp, horizontal = 4.dp),
            ) {
                Text(
                    text = nav.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
            HorizontalDivider()
        }
    }
}
