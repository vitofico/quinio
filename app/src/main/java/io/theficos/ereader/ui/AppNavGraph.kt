package io.theficos.ereader.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.data.sync.SyncEnqueuer
import io.theficos.ereader.di.AppContainer
import io.theficos.ereader.di.detailsOwner
import io.theficos.ereader.notify.OpenRequest
import io.theficos.ereader.queue.queueCatalogKey
import io.theficos.ereader.ui.bookdetail.BookDetailScreen
import io.theficos.ereader.ui.bookdetail.BookDetailSheet
import io.theficos.ereader.ui.bookdetail.BookDetailViewModel
import io.theficos.ereader.ui.bookdetail.InsightAuditScreen
import io.theficos.ereader.ui.bookdetail.InsightAuditViewModel
import io.theficos.ereader.ui.main.ProfilePage
import io.theficos.ereader.ui.main.ProfileScreen
import io.theficos.ereader.ui.settings.SettingsPage
import io.theficos.ereader.ui.catalog.CatalogSource
import io.theficos.ereader.ui.catalog.CatalogScreen
import io.theficos.ereader.ui.catalog.CatalogViewModel
import io.theficos.ereader.ui.catalogdetail.CatalogDetailScreen
import io.theficos.ereader.ui.catalogdetail.CatalogDetailViewModel
import io.theficos.ereader.ui.components.catalogCoverScope
import io.theficos.ereader.ui.convert.inReadingQueue
import io.theficos.ereader.ui.convert.ConversionsScreen
import io.theficos.ereader.ui.convert.ConversionsViewModel
import io.theficos.ereader.ui.library.LibraryInsightsScreen
import io.theficos.ereader.ui.library.LibraryInsightsViewModel
import io.theficos.ereader.ui.library.LibraryScreen
import io.theficos.ereader.ui.library.LibraryViewModel
import io.theficos.ereader.ui.main.MainScaffold
import io.theficos.ereader.ui.main.Tab
import io.theficos.ereader.ui.onboarding.CatalogCheck
import io.theficos.ereader.ui.onboarding.CloudComingSoonScreen
import io.theficos.ereader.ui.onboarding.ConnectServerScreen
import io.theficos.ereader.ui.onboarding.ConnectServerViewModel
import io.theficos.ereader.ui.onboarding.QuireSignInScreen
import io.theficos.ereader.ui.onboarding.WelcomeScreen
import io.theficos.ereader.ui.onboarding.pickStartDestination
import io.theficos.ereader.ui.reader.HighlightsDiscussionViewModel
import io.theficos.ereader.ui.reader.ReaderScreen
import io.theficos.ereader.ui.reader.ReaderViewModel
import io.theficos.ereader.ui.scan.ScanResultScreen
import io.theficos.ereader.ui.scan.ScanResultViewModel
import io.theficos.ereader.ui.scan.ScanScreen
import io.theficos.ereader.ui.scan.ScanViewModel
import io.theficos.ereader.ui.settings.CatalogUploadQuestion
import io.theficos.ereader.ui.settings.CatalogsViewModel
import io.theficos.ereader.ui.settings.LicensesScreen
import io.theficos.ereader.ui.settings.SettingsScreen
import io.theficos.ereader.ui.settings.SettingsViewModel
import io.theficos.ereader.ui.settings.WHATS_NEW_LATEST_ENTRY_ID
import io.theficos.ereader.ui.settings.WhatsNewScreen
import io.theficos.ereader.ui.stats.ReadingStatsScreen
import io.theficos.ereader.ui.stats.ReadingStatsViewModel
import io.theficos.ereader.ui.theme.AppTheme
import io.theficos.quire.R
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// The contextual label belongs to the first edition of What's new.
private const val HIGHLIGHTS_DISCOVERY_ENTRY_ID = "reading-pause"

@Composable
fun AppNavGraph(
    container: AppContainer,
    appTheme: AppTheme,
    nav: NavHostController = rememberNavController(),
    /** Notification taps: a book to open at its place, or a catalog to browse. */
    openRequests: Flow<OpenRequest> = emptyFlow(),
) {
    val queueOwner by container.highlightRepository.ownerScopes.collectAsState(initial = container.highlightRepository.ownerScope)
    val queueStore = remember(queueOwner) { container.queues.store(queueOwner) }
    var catalogSearch by remember(queueOwner) { mutableStateOf<String?>(null) }
    val recoveryScope = rememberCoroutineScope()
    var missingDownload by remember { mutableStateOf<Long?>(null) }
    var restoringDownload by remember { mutableStateOf(false) }
    var restoreDownloadFailed by remember { mutableStateOf(false) }
    val openLibraryBook: (Long) -> Unit = { id ->
        recoveryScope.launch {
            val document = container.documentRepository.findById(id)
            if (document != null && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { java.io.File(document.localPath).isFile }) nav.navigate("reader/$id")
            else { missingDownload = id; restoreDownloadFailed = false }
        }
    }
    missingDownload?.let { id ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { if (!restoringDownload) missingDownload = null },
            title = { Text(stringResource(R.string.storage_restore_title)) },
            text = { Text(stringResource(if (restoreDownloadFailed) R.string.storage_restore_failed else R.string.storage_restore_hint)) },
            confirmButton = {
                TextButton(enabled = !restoringDownload, onClick = {
                    restoringDownload = true
                    recoveryScope.launch {
                        val restored = runCatching { container.restoreDownload(id) }.getOrDefault(false)
                        restoringDownload = false
                        if (restored) { missingDownload = null; nav.navigate("reader/$id") }
                        else restoreDownloadFailed = true
                    }
                }) { Text(stringResource(if (restoringDownload) R.string.storage_restoring else if (restoreDownloadFailed) R.string.common_try_again else R.string.storage_restore_title)) }
            },
            dismissButton = { TextButton(enabled = !restoringDownload, onClick = { missingDownload = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    // First-launch gating (A-2), picked once on cold launch. Recomputing it would hand the
    // NavHost a new graph when signing in after onboarding, which empties the back stack.
    val startDestination = remember {
        pickStartDestination(
            hasAccount = container.credentialStore.getAccount() != null ||
                container.credentialStore.catalogSession() != null,
            welcomeCompleted = container.welcomePreferencesStore.isCompleted(),
        )
    }
    // Re-auth gating for NativeAuth (Bearer) sessions. The store raises this
    // when the session token expires or a request comes back 401 — there's no
    // refresh token, so the only recovery is signing in again. We probe expiry
    // once on entry, then route to the connect screen whenever the signal
    // flips true mid-session. A successful re-login clears the signal (the
    // store resets it on save) and the connect screen navigates onward.
    LaunchedEffect(Unit) { container.credentialStore.checkSessionExpiry() }
    val needsReauth by container.credentialStore.needsReauth.collectAsState()
    LaunchedEffect(needsReauth) {
        if (needsReauth) {
            nav.navigate("quire-sign-in") { launchSingleTop = true }
        }
    }
    // A device still syncing with its Calibre login asks once per launch whether the
    // reader already has a Quire account (signed in silently) or may create one.
    var legacyMigration = ConnectServerViewModel.LegacyMigration.UNKNOWN
    if (container.credentialStore.accountFlow.collectAsState().value is AccountCredentials.Basic) {
        val claim: ConnectServerViewModel = viewModel(
            key = "legacy-claim",
            factory = viewModelFactory { initializer { connectServerViewModel(container) } },
        )
        LaunchedEffect(Unit) { claim.claimLegacyAccount() }
        val migration by claim.legacyMigration.collectAsState()
        legacyMigration = migration
        LaunchedEffect(migration) {
            if (migration == ConnectServerViewModel.LegacyMigration.OFFERED &&
                container.welcomePreferencesStore.takeMigrationPrompt()
            ) {
                nav.navigate("quire-sign-in") { launchSingleTop = true }
            }
        }
    }
    // One list for the whole app: Settings edits it, and the sign-in question can come up anywhere.
    val catalogsVm: CatalogsViewModel = viewModel(
        key = "catalogs",
        factory = viewModelFactory {
            initializer {
                CatalogsViewModel(
                    container.credentialStore,
                    container.catalogSyncRepository,
                    check = CatalogCheck(gutenbergFallback = container.gutenbergFallback),
                    openCatalogs = container.openCatalogs,
                )
            }
        },
    )
    CatalogUploadQuestion(catalogsVm)
    // The tab the home screen should switch to the next time it composes.
    var pendingTab by remember { mutableStateOf<Tab?>(null) }
    var catalogSource by remember { mutableStateOf<CatalogSource?>(null) }
    var profilePage by remember { mutableStateOf<ProfilePage?>(null) }
    var settingsPage by remember { mutableStateOf<SettingsPage?>(null) }
    fun showHome(tab: Tab) {
        pendingTab = tab
        if (nav.currentDestination?.route != "home" && !nav.popBackStack("home", false)) {
            nav.navigate("home") { launchSingleTop = true }
        }
    }
    fun openQueue() {
        catalogSearch = null
        catalogSource = CatalogSource.QUEUE
        showHome(Tab.CATALOG)
    }
    LaunchedEffect(openRequests) {
        openRequests.collect { request ->
            when (request) {
                is OpenRequest.Book -> nav.navigate("reader/${request.id}") {
                    popUpTo("home")
                }
                OpenRequest.Queue -> openQueue()
                is OpenRequest.Catalog -> {
                    container.credentialStore.setActiveCatalog(request.id)
                    catalogSearch = null
                    catalogSource = CatalogSource.OPDS
                    showHome(Tab.CATALOG)
                }
            }
        }
    }
    NavHost(navController = nav, startDestination = startDestination) {
        composable("welcome") {
            InsetSurface {
                WelcomeScreen(
                    onConnectServer = { nav.navigate("connect-server") },
                    onCloudSignIn = { nav.navigate("cloud-coming-soon") },
                    onSkipOffline = {
                        container.welcomePreferencesStore.markCompleted()
                        nav.navigate("home") {
                            popUpTo("welcome") { inclusive = true }
                        }
                    },
                )
            }
        }
        composable("connect-server") {
            val vm: ConnectServerViewModel = viewModel(
                factory = viewModelFactory { initializer { connectServerViewModel(container) } },
            )
            InsetSurface {
                ConnectServerScreen(
                    viewModel = vm,
                    onBack = { nav.popBackStack() },
                    onCompleted = {
                        container.welcomePreferencesStore.markCompleted()
                        nav.navigate("home") {
                            // A returning session starts at home, so welcome may not exist.
                            // Replace the old stack in either case, including Completed login.
                            popUpTo(nav.graph.startDestinationId) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                )
            }
        }
        composable("quire-sign-in") {
            val vm: ConnectServerViewModel = viewModel(
                factory = viewModelFactory { initializer { connectServerViewModel(container) } },
            )
            InsetSurface {
                QuireSignInScreen(
                    viewModel = vm,
                    onBack = { nav.popBackStack() },
                    onCompleted = {
                        if (vm.isReauthentication) {
                            nav.navigate("home") {
                                popUpTo(nav.graph.startDestinationId) { inclusive = true }
                                launchSingleTop = true
                            }
                        } else {
                            nav.popBackStack()
                        }
                    },
                )
            }
        }
        composable("cloud-coming-soon") {
            InsetSurface {
                CloudComingSoonScreen(onBack = { nav.popBackStack() })
            }
        }
        composable("home") {
            val libVm: LibraryViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        LibraryViewModel(
                            docs = container.documentRepository,
                            progress = container.progressRepository,
                            syncOrchestrator = container.syncOrchestrator,
                            booksDir = container.booksDir,
                            libraryPreferencesStore = container.libraryPreferencesStore,
                            credentialStore = container.credentialStore,
                            sharedStates = container.librarySyncStates,
                            readd = { container.readdToSharedLibrary(it) },
                            restoreInProgress = { onProgress -> container.runRestoreInProgress(onProgress) },
                            shownDetails = container.bookDetailsRepository.shown,
                        )
                    }
                },
            )
            // Destination models survive a detail push and are cleared with the back-stack
            // entry, so their work is retained on return and cancelled when the entry leaves.
            val catVm: CatalogViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        CatalogViewModel(
                            client = container.opdsClient,
                            docs = container.documentRepository,
                            credentialStore = container.credentialStore,
                            catalogPreferencesStore = container.catalogPreferencesStore,
                            pullCatalogs = { container.catalogSyncRepository.pull() },
                            shownDetails = container.bookDetailsRepository.shown,
                            openCatalogs = container.openCatalogs,
                        )
                    }
                },
            )
            val setVm: SettingsViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        SettingsViewModel(
                            store = container.credentialStore,
                            readerStore = container.readerPreferencesStore,
                            appThemeStore = container.appThemePreferencesStore,
                            syncStateDao = container.syncStateDao,
                            booksDir = container.booksDir,
                            aiRepository = container.aiRepository,
                            insightSyncRepository = container.insightSyncRepository,
                            insightDao = container.insightDao,
                            restoreInProgress = { onProgress -> container.runRestoreInProgress(onProgress) },
                            libraryPreferencesStore = container.libraryPreferencesStore,
                            hasStoredDetails = container.bookDetailsRepository.hasStored,
                            readingStats = container.readingStats,
                            storageBudget = container.downloadStorage,
                            restoreDownload = container::restoreDownload,
                            loadGuestPreview = container::guestImportPreview,
                            importGuestData = container::importGuestData,
                            syncWork = SyncEnqueuer.observe(container.appContext),
                        )
                    }
                },
            )
            val hostedAccount by container.credentialStore.accountFlow.collectAsState()
            var recapBook by remember(hostedAccount) { mutableStateOf<io.theficos.ereader.core.model.Document?>(null) }
            recapBook?.let { io.theficos.ereader.ui.library.LocalRecap(container, it) { recapBook = null } }
            MainScaffold(stateOwner = queueOwner, requestedTab = pendingTab, onTabRequestHandled = { pendingTab = null }) { tab, padding ->
                if (tab == Tab.LIBRARY || tab == Tab.CATALOG) ArtworkRefresh(container)
                when (tab) {
                    Tab.LIBRARY -> LibraryScreen(
                        queueStore = queueStore,
                        onQuireSignIn = { nav.navigate("quire-sign-in") { launchSingleTop = true } },
                        viewModel = libVm,
                        onOpenBook = openLibraryBook,
                        onShowDetails = { id -> nav.navigate("book/$id") },
                        onNotebook = { nav.navigate("library/notebook") },
                        onPlan = ::openQueue,
                        onRecap = { recapBook = it },
                        sideloadImporter = container.sideloadImporter,
                        conversions = container.conversionRepository,
                        contentPadding = padding,
                    )
                    Tab.CATALOG -> {
                        val hosted = remember(hostedAccount) { container.hostedBooksRepository() }
                        val conversions: ConversionsViewModel = viewModel(
                            key = "conversions:$queueOwner",
                            factory = viewModelFactory { initializer { ConversionsViewModel(container.conversionRepository) } },
                        )
                        val pdfs by conversions.conversions.collectAsState()
                        // The server may have sync enabled without EPUB storage. Transport
                        // errors are temporary, only an explicit 404 rules out this source.
                        var storageUnavailable by remember(hosted) { mutableStateOf(false) }
                        LaunchedEffect(hosted) {
                            if (hosted != null) {
                                try {
                                    hosted.client.capabilities()
                                } catch (e: io.theficos.ereader.data.library.hosted.HostedBooksException) {
                                    storageUnavailable = e.status == 404
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    // Let the hosted pane report a temporary outage and retry.
                                }
                            }
                        }
                        CatalogScreen(
                            conversionCount = pdfs.orEmpty().count { it.inReadingQueue() },
                            queueStore = queueStore,
                            requestedSource = catalogSource,
                            onSourceHandled = { catalogSource = null },
                            initialSearch = catalogSearch,
                            onSearchHandled = { catalogSearch = null },
                            viewModel = catVm,
                            catalogsViewModel = catalogsVm,
                            contentPadding = padding,
                            onShowDetails = { pub ->
                                val key = container.catalogDetailRegistry.put(pub)
                                nav.navigate("catalog-detail/$key")
                            },
                            onScan = { nav.navigate("scan") },
                            queueContent = {
                                val books by remember { container.documentRepository.observeLibrary() }.collectAsState(emptyList())
                                io.theficos.ereader.ui.library.ReadingPlanScreen(
                                    queueStore = queueStore, owner = queueOwner, books = books,
                                    sideloadImporter = container.sideloadImporter,
                                    conversions = conversions,
                                    onHistory = { nav.navigate("library/conversions") },
                                    onSourceBook = { id -> nav.navigate("book/$id") },
                                    onInsights = {
                                        profilePage = ProfilePage.RECOMMENDATIONS
                                        showHome(Tab.PROFILE)
                                    },
                                    onSearchCatalog = { title ->
                                        catalogSearch = title
                                        catalogSource = CatalogSource.OPDS
                                    },
                                    locator = { container.progressRepository.get(it)?.locator },
                                    onOpen = openLibraryBook,
                                )
                            },
                            hostedContent = if (hosted == null || storageUnavailable) null else ({
                                androidx.compose.runtime.key(hostedAccount) {
                                    val books by remember { container.documentRepository.observeLibrary() }.collectAsState(emptyList())
                                    var onDevice by remember { mutableStateOf(emptyMap<String, Long>()) }
                                    LaunchedEffect(books) {
                                        onDevice = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            books.filter { java.io.File(it.localPath).isFile }
                                                .mapNotNull { book -> book.identity.contentHash?.let { it to book.id } }.toMap()
                                        }
                                    }
                                    io.theficos.ereader.ui.hosted.HostedBooksScreen(
                                        repository = hosted,
                                        onDevice = onDevice,
                                        titleFor = { hash -> books.firstOrNull { it.identity.contentHash == hash }?.title },
                                        onOpen = openLibraryBook,
                                    )
                                }
                            }),
                        )
                    }
                    Tab.PROFILE -> ProfileScreen(
                        contentPadding = padding,
                        requestedPage = profilePage,
                        onPageHandled = { profilePage = null },
                        statistics = {
                            val vm: ReadingStatsViewModel = viewModel(
                                key = "stats:$queueOwner",
                                factory = viewModelFactory {
                                    initializer {
                                        ReadingStatsViewModel(
                                            repository = container.readingStats,
                                            owner = { container.credentialStore.getAccount()?.detailsOwner() },
                                            fetchLibrary = container.libraryClient::getStats,
                                            libraryCache = container.libraryStatsCache,
                                            activitySync = container.readingActivitySync,
                                            legacySignIn = { container.credentialStore.getAccount() is AccountCredentials.Basic },
                                        )
                                    }
                                },
                            )
                            ReadingStatsScreen(viewModel = vm)
                        },
                        recommendations = {
                            val vm: LibraryInsightsViewModel = viewModel(
                                key = "insights:$queueOwner",
                                factory = viewModelFactory { initializer { container.libraryInsightsViewModelFactory.create() } },
                            )
                            val scope = rememberCoroutineScope()
                            val books by remember { container.documentRepository.observeLibrary() }.collectAsState(emptyList())
                            val picks by container.taste.picks.collectAsState()
                            LibraryInsightsScreen(
                                picks = picks, books = books, queueStore = queueStore,
                                viewModel = vm, onOpenQueue = ::openQueue,
                                onShowDetails = { id -> nav.navigate("book/$id") },
                                onOpenBook = { identity ->
                                    scope.launch {
                                        container.documentRepository.findByIdentity(identity)?.let { openLibraryBook(it.id) }
                                    }
                                },
                                onOpenWeb = rememberWebLinkOpener(),
                                onOpenSettings = {
                                    settingsPage = SettingsPage.AI
                                    showHome(Tab.SETTINGS)
                                },
                            )
                        },
                    )
                    Tab.SETTINGS -> {
                        val lastSeen by container.whatsNewPreferencesStore.lastSeenEntryId.collectAsState()
                        SettingsScreen(
                            viewModel = setVm,
                            queueStore = queueStore,
                            ratingStore = container.ratings,
                            activitySync = container.readingActivitySync,
                            requestedPage = settingsPage,
                            onPageRequestHandled = { settingsPage = null },
                            catalogsViewModel = catalogsVm,
                            contentPadding = padding,
                            legacyMigration = legacyMigration,
                            onQuireSignIn = { nav.navigate("quire-sign-in") { launchSingleTop = true } },
                            onNavigateToLicenses = { nav.navigate("licenses") },
                            hasUnreadUpdates = lastSeen != WHATS_NEW_LATEST_ENTRY_ID,
                            onNavigateToWhatsNew = { nav.navigate("whats-new") { launchSingleTop = true } },
                            notificationFeatures = container.notificationFeatures,
                        )
                    }
                }
            }
        }
        composable("library/notebook") {
            val owner by container.highlightRepository.ownerScopes.collectAsState(initial = container.highlightRepository.ownerScope)
            androidx.compose.runtime.key(owner) {
                val notes by remember(owner) { container.highlightRepository.observeNotebook() }.collectAsState(emptyList())
                val books by remember { container.documentRepository.observeLibrary() }.collectAsState(emptyList())
                val notebookDiscussion: HighlightsDiscussionViewModel = viewModel(
                    key = "notebook-discussion:$owner",
                    factory = viewModelFactory {
                        initializer {
                            HighlightsDiscussionViewModel(
                                limits = container.highlightsDiscussLimits,
                                discuss = container.aiRepository::discussHighlights,
                            )
                        }
                    },
                )
                io.theficos.ereader.ui.reader.NotebookScreen(
                    discussion = notebookDiscussion,
                    items = notes, ownerScope = owner,
                    canOpen = { note -> books.any { it.identity.contentHash == note.identity.contentHash } },
                    onOpen = { note ->
                        books.firstOrNull { it.identity.contentHash == note.identity.contentHash }?.let { book ->
                            nav.navigate("reader/${book.id}?highlight=${Uri.encode(note.id)}")
                        }
                    },
                    onBack = { nav.popBackStack() },
                )
            }
        }
        composable(
            "reader/{docId}?highlight={highlightId}",
            arguments = listOf(
                navArgument("docId") { type = NavType.LongType },
                navArgument("highlightId") { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
        ) { backStack ->
            val docId = backStack.arguments!!.getLong("docId")
            val vm: ReaderViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        container.readerViewModel(docId)
                    }
                },
            )
            // Quiet while reading and the reminder's "read today" follow this entry's lifecycle:
            // shown while the book is on screen; hidden when it is closed, covered by another
            // screen, or the app goes to the background. Keyed per entry, so a second reader
            // opened from a notification is counted on its own.
            val features = container.notificationFeatures
            val entryKey = backStack.id
            val entryLifecycle = backStack.lifecycle
            LaunchedEffect(entryLifecycle, vm) {
                entryLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    // One successful open per visible interval. A failed parse is not a read.
                    vm.state.first { it is io.theficos.ereader.ui.reader.ReaderUiState.Open }
                    features.onReaderOpened(docId)
                }
            }
            DisposableEffect(entryLifecycle) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> features.onReaderShown(entryKey, docId)
                        Lifecycle.Event.ON_STOP -> features.onReaderHidden(entryKey)
                        else -> Unit
                    }
                }
                entryLifecycle.addObserver(observer)
                onDispose {
                    entryLifecycle.removeObserver(observer)
                    features.onReaderHidden(entryKey)
                }
            }
            val discussion: HighlightsDiscussionViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        HighlightsDiscussionViewModel(
                            limits = container.highlightsDiscussLimits,
                            discuss = container.aiRepository::discussHighlights,
                        )
                    }
                },
            )
            val highlightsOpened by container.whatsNewPreferencesStore.highlightsOpened.collectAsState()
            ReaderScreen(
                initialHighlightId = backStack.arguments?.getString("highlightId"),                viewModel = vm,
                appTheme = appTheme,
                onClose = { nav.popBackStack() },
                highlightsAreNew = WHATS_NEW_LATEST_ENTRY_ID == HIGHLIGHTS_DISCOVERY_ENTRY_ID && !highlightsOpened,
                onHighlightsOpened = container.whatsNewPreferencesStore::markHighlightsOpened,
                detailsSheet = { onDismiss ->
                    // Scoped to the reader's back-stack entry: built the first time the sheet
                    // opens (so no insight lookup runs for a book nobody asked about), kept
                    // while the book is open, and cleared with it.
                    ArtworkRefresh(container)
                    BookDetailSheet(
                        queueStore = queueStore,
                        onOpenQueue = { onDismiss(); openQueue() },
                        viewModel = bookDetailViewModel(container, docId),
                        onDismiss = onDismiss,
                    )
                },
                discussion = discussion,
            )
        }
        composable(
            "book/{id}",
            arguments = listOf(navArgument("id") { type = NavType.LongType }),
        ) { backStack ->
            val id = backStack.arguments!!.getLong("id")
            val vm = bookDetailViewModel(container, id)
            // Load the insight again after the audit screen invalidates the cached row,
            // so the book detail naturally regenerates (or shows nothing) on
            // return.
            val savedStateHandle = backStack.savedStateHandle
            val invalidatedFlow = savedStateHandle
                .getStateFlow("insight_invalidated", false)
            val invalidated by invalidatedFlow.collectAsState()
            LaunchedEffect(invalidated) {
                if (invalidated) {
                    savedStateHandle["insight_invalidated"] = false
                    vm.retry()
                }
            }
            ArtworkRefresh(container)
            BookDetailScreen(
                queueStore = queueStore,
                onOpenQueue = { openQueue() },
                viewModel = vm,
                // Back from the book returns to wherever the details were opened from.
                onOpenReader = { docId ->
                    nav.navigate("reader/$docId") { popUpTo("book/{id}") { inclusive = true } }
                },
                onInspectInsight = { docId -> nav.navigate("book/$docId/inspect-insight") },
                onBack = { nav.popBackStack() },
            )
        }
        composable(
            "book/{id}/inspect-insight",
            arguments = listOf(navArgument("id") { type = NavType.LongType }),
        ) { backStack ->
            val id = backStack.arguments!!.getLong("id")
            val vm: InsightAuditViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { container.insightAuditViewModelFactory.create(id) }
                },
            )
            InsightAuditScreen(
                viewModel = vm,
                onBack = { nav.popBackStack() },
                onInvalidated = {
                    nav.previousBackStackEntry?.savedStateHandle
                        ?.set("insight_invalidated", true)
                    nav.popBackStack()
                },
            )
        }
        composable(
            "catalog-detail/{key}",
            arguments = listOf(navArgument("key") { type = NavType.StringType }),
        ) { backStack ->
            val key = backStack.arguments!!.getString("key")!!
            val publication = remember(key) { container.catalogDetailRegistry.get(key) }
            InsetSurface {
                if (publication == null) {
                    CatalogDetailUnavailable(onBack = { nav.popBackStack() })
                } else {
                    val vm: CatalogDetailViewModel = viewModel(
                        factory = viewModelFactory {
                            initializer { checkNotNull(container.catalogDetailViewModelFactory.create(key)) }
                        },
                    )
                    ArtworkRefresh(container)
                    val catalog by container.credentialStore.activeCatalog.collectAsState()
                    CatalogDetailScreen(
                        queueStore = queueStore,
                        coverScope = catalogCoverScope(queueStore.owner, catalog?.let(::queueCatalogKey)),
                        onOpenQueue = { openQueue() },
                        viewModel = vm,
                        onBack = { nav.popBackStack() },
                    )
                }
            }
        }
        composable("scan") {
            val vm: ScanViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        ScanViewModel(
                            lookup = { isbn -> container.openLibraryClient.lookupByIsbn(isbn) },
                            runAffinity = { body -> container.libraryClient.affinity(body) },
                            onReauth = { container.credentialStore.notifyUnauthorized() },
                        )
                    }
                },
            )
            ScanScreen(
                viewModel = vm,
                onResult = { data ->
                    val key = container.scanResultRegistry.put(data)
                    nav.navigate("scan-result/$key") { launchSingleTop = true }
                },
                onBack = { nav.popBackStack() },
            )
        }
        composable(
            "scan-result/{key}",
            arguments = listOf(navArgument("key") { type = NavType.StringType }),
        ) { backStack ->
            val key = backStack.arguments!!.getString("key")!!
            val data = remember(key) { container.scanResultRegistry.get(key) }
            if (data == null) {
                InsetSurface { CatalogDetailUnavailable(onBack = { nav.popBackStack() }) }
            } else {
                val vm: ScanResultViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer {
                            ScanResultViewModel(data = data, ai = container.aiRepository)
                        }
                    },
                )
                ScanResultScreen(
                    queueStore = queueStore,
                    onOpenQueue = { openQueue() },
                    viewModel = vm,
                    onBack = { nav.popBackStack() },
                )
            }
        }
        composable("licenses") {
            LicensesScreen(onBack = { nav.popBackStack() })
        }
        composable("whats-new") {
            LaunchedEffect(Unit) { container.whatsNewPreferencesStore.markSeen(WHATS_NEW_LATEST_ENTRY_ID) }
            WhatsNewScreen(onBack = { nav.popBackStack() })
        }
        composable("library/conversions") {
            val vm: ConversionsViewModel = viewModel(
                factory = viewModelFactory { initializer { ConversionsViewModel(container.conversionRepository) } },
            )
            ConversionsScreen(
                viewModel = vm,
                onBack = { nav.popBackStack() },
                onOpenBook = openLibraryBook,
            )
        }
    }
}

/**
 * Full-bleed surface that insets its content by [WindowInsets.safeDrawing] (system bars +
 * display cutout + IME). The app is edge-to-edge (see MainActivity), so screens that don't
 * already manage their own insets via a Material3 Scaffold/TopAppBar are wrapped in this to
 * keep content clear of the system bars and the keyboard. The outer Surface paints behind
 * the (opaque) bars so there's no window-background seam.
 */
@Composable
private fun InsetSurface(content: @Composable () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            content()
        }
    }
}

@Composable
private fun CatalogDetailUnavailable(onBack: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.ui_this_catalog_entry_is_no_longer_available),
                style = MaterialTheme.typography.bodyLarge,
            )
            TextButton(onClick = onBack) { Text(stringResource(R.string.common_back)) }
        }
    }
}

private fun connectServerViewModel(container: AppContainer) = ConnectServerViewModel(
    credentialStore = container.credentialStore,
    catalogs = container.catalogSyncRepository,
    legacyHighlightScopeFor = container::legacyHighlightScopeFor,
    catalogCheck = CatalogCheck(gutenbergFallback = container.gutenbergFallback),
)

/** A book-details view model owned by the current back-stack entry, so it is cleared with it. */
@Composable
private fun bookDetailViewModel(container: AppContainer, documentId: Long): BookDetailViewModel =
    viewModel(
        factory = viewModelFactory {
            initializer { container.bookDetailViewModelFactory.create(documentId) }
        },
    )

@Composable
private fun ArtworkRefresh(container: AppContainer) {
    androidx.lifecycle.compose.LifecycleResumeEffect(container) {
        container.showArtwork(true)
        onPauseOrDispose { container.showArtwork(false) }
    }
}
