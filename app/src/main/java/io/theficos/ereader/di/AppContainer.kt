package io.theficos.ereader.di

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.auth.CalibreCredentialStore
import io.theficos.ereader.core.identity.extractIdentity
import io.theficos.ereader.core.metadata.readOpfBundle
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.ai.AiClient
import io.theficos.ereader.data.ai.AiRepository
import io.theficos.ereader.data.ai.BookCoverSync
import io.theficos.ereader.data.ai.BookDetailsRepository
import io.theficos.ereader.data.ai.CatalogInsightStash
import io.theficos.ereader.data.ai.DiscussLimits
import io.theficos.ereader.data.ai.InsightSyncRepository
import io.theficos.ereader.data.library.LibraryClient
import io.theficos.ereader.data.library.LibraryUploader
import io.theficos.ereader.data.library.convert.ConversionDependencies
import io.theficos.ereader.data.library.convert.ConversionRepository
import io.theficos.ereader.data.library.convert.ConversionScheduler
import io.theficos.ereader.data.library.convert.ConvertClient
import io.theficos.ereader.data.library.convert.ImportOutcome
import io.theficos.ereader.data.library.sync.LibraryMirrorSynchronizer
import io.theficos.ereader.data.library.sync.LibraryMirrorSession
import io.theficos.ereader.data.library.sync.LibraryMirrorPushDependencies
import io.theficos.ereader.data.library.sync.LibraryMirrorPushScheduler
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.ProgressRepository
import io.theficos.ereader.data.local.HighlightRepository
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.data.local.db.ProgressDao
import io.theficos.ereader.data.opds.BookDownloader
import io.theficos.ereader.data.opds.CatalogSyncClient
import io.theficos.ereader.data.opds.CatalogSyncRepository
import io.theficos.ereader.data.opds.GutenbergFallback
import io.theficos.ereader.data.opds.OpdsClient
import io.theficos.ereader.data.opds.OpdsHttpClient
import io.theficos.ereader.data.opds.OpenLibraryClient
import io.theficos.ereader.data.sync.HighlightSyncer
import io.theficos.ereader.data.sync.SyncClient
import io.theficos.ereader.data.sync.SyncDependencies
import io.theficos.ereader.data.sync.SyncEnqueuer
import io.theficos.ereader.data.sync.SyncOrchestrator
import io.theficos.ereader.domain.restore.EditionAlreadyPresent
import io.theficos.ereader.domain.restore.EditionChanged
import io.theficos.ereader.domain.restore.RestoreLoginRequired
import io.theficos.ereader.domain.restore.RestoreInProgressUseCase
import io.theficos.ereader.domain.restore.RestoreSummary
import io.theficos.ereader.notify.AndroidDoNotDisturb
import io.theficos.ereader.notify.NotificationFeatures
import io.theficos.ereader.notify.NotificationPreferencesStore
import io.theficos.ereader.notify.QuietWhileReading
import io.theficos.ereader.notify.WorkManagerQuietSafetyNet
import io.theficos.ereader.reader.ReaderPreferencesStore
import io.theficos.ereader.reader.ReadiumFactory
import io.theficos.ereader.sideload.SideloadFailure
import io.theficos.ereader.sideload.SideloadImporter
import io.theficos.ereader.sideload.SideloadResult
import io.theficos.ereader.ui.bookdetail.AppInsightAuditSource
import io.theficos.ereader.ui.bookdetail.BookDetailViewModel
import io.theficos.ereader.ui.bookdetail.InsightAuditViewModel
import io.theficos.ereader.ui.catalog.CatalogPreferencesStore
import io.theficos.ereader.ui.catalog.OpenCatalog
import io.theficos.ereader.ui.catalog.OpenCatalogs
import io.theficos.ereader.ui.catalogdetail.AiRepositoryAdapter
import io.theficos.ereader.ui.catalogdetail.CatalogAiPort
import io.theficos.ereader.ui.catalogdetail.CatalogDetailRegistry
import io.theficos.ereader.ui.catalogdetail.CatalogDetailViewModel
import io.theficos.ereader.ui.library.LibraryInsightsViewModel
import io.theficos.ereader.ui.library.LibraryPreferencesStore
import io.theficos.ereader.ui.onboarding.ConnectServerViewModel
import io.theficos.ereader.ui.onboarding.WelcomePreferencesStore
import io.theficos.ereader.ui.reader.memoryAccountKey
import io.theficos.ereader.ui.settings.DownloadStorageBudget
import io.theficos.ereader.ui.settings.StorageOwner
import io.theficos.ereader.ui.settings.GuestImportPreview
import io.theficos.ereader.ui.settings.GuestImportChoices
import io.theficos.ereader.ui.settings.WhatsNewPreferencesStore
import io.theficos.ereader.ui.stats.LibraryStatsCache
import io.theficos.ereader.ui.stats.ReadingStatsRepository
import io.theficos.ereader.ui.stats.ReadingActivitySync
import io.theficos.ereader.ui.scan.ScanResultRegistry
import io.theficos.ereader.ui.theme.AppThemePreferencesStore
import io.theficos.quire.R
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/**
 * URL that the sync, library and AI clients should target, or null when this
 * account has no quinio-server behind it at all.
 *
 * A null here is the single hard gate that makes an OPDS-only account
 * reader-only (issue #101). Every client already treats null as "not
 * configured": [SyncClient] returns `Unauthorized`, [AiClient] and
 * [LibraryClient] throw an exception their callers already catch. Expressing
 * the gate as an exhaustive `when` rather than a feature flag means a future
 * account variant cannot silently inherit server access: this stops compiling
 * until someone decides what it should do.
 */
internal fun AccountCredentials.quireServerUrlOrNull(): String? = when (this) {
    is AccountCredentials.Basic -> quireServerUrl ?: baseUrl
    is AccountCredentials.Bearer -> baseUrl
    is AccountCredentials.OpdsOnly -> null
}

/** Who stored book details belong to: this account on this server, or null with no Quire server. */
internal fun AccountCredentials.detailsOwner(): String? = quireServerUrlOrNull()?.let { accountOwner(it, subject) }

/** An account on a Quire server, as book details and PDF conversions record their owner. */
internal fun accountOwner(serverUrl: String, subject: String): String = "$serverUrl $subject"

/** The device's default network and its capabilities, or null while it has none. */
private fun defaultNetwork(context: Context): Flow<Pair<Network, NetworkCapabilities>?> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            trySend(network to capabilities)
        }
        override fun onLost(network: Network) {
            trySend(null)
        }
    }
    trySend(connectivity.activeNetwork?.let { network -> connectivity.getNetworkCapabilities(network)?.let { network to it } })
    connectivity.registerDefaultNetworkCallback(callback)
    awaitClose { connectivity.unregisterNetworkCallback(callback) }
}

/**
 * Once when a network arrives and once when it proves to reach the internet. Signal strength and
 * bandwidth estimates change the capabilities all the time and are no reason to sync again.
 * A home network without internet still counts: the server may be on it. So does moving straight
 * from mobile data to Wi-Fi, which Android reports without a gap in between.
 */
internal fun Flow<Pair<Network, NetworkCapabilities>?>.connections(): Flow<Unit> =
    map { it?.let { (network, now) -> network to now.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) } }
        .distinctUntilChanged().filterNotNull().map { }

/** Key of the reading-pause notes kept on a device with no account. */
internal const val DEVICE_MEMORY_KEY = "device-local"

internal fun AccountCredentials?.readerMemoryKey(): String =
    this?.let { memoryAccountKey(it.baseUrl, it.subject) } ?: DEVICE_MEMORY_KEY

internal fun AccountCredentials.catalogInsightScope(catalog: AccountCredentials.OpdsOnly?): String? {
    val service = quireServerUrlOrNull() ?: return null
    if (catalog == null) return null
    val input = listOf(service, subject, catalog.baseUrl, catalog.username.orEmpty())
        .joinToString("") { "${it.length}:$it" }
    return MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

class AppContainer internal constructor(context: Context, private val db: EReaderDatabase) {
    constructor(context: Context) : this(context, EReaderDatabase.build(context.applicationContext))

    internal val queues by lazy { io.theficos.ereader.queue.ReadingQueues(this) }
    internal val queueDocumentDao get() = db.documentDao()
    internal val appContext = context.applicationContext

    val credentialStore: CalibreCredentialStore = CalibreCredentialStore(appContext)

    val opdsHttp = OpdsHttpClient(credentialStore)
    val gutenbergFallback = GutenbergFallback(File(appContext.cacheDir, "gutenberg/pg_catalog.csv"))
    val opdsClient: OpdsClient = OpdsClient(
        opdsHttp.okHttp,
        searchFallbacks = { openCatalogs.mapNotNull { it.search } },
        gutenbergFallback = gutenbergFallback,
        locale = { appContext.resources.configuration.locales[0] },
    )
    val booksDir: File = File(appContext.filesDir, "books")
    val bookDownloader: BookDownloader = BookDownloader(
        okHttp = opdsHttp.okHttp,
        booksDir = booksDir,
    )

    val memoryBookmarkDao = db.memoryBookmarkDao()
    private val progressScopes = credentialStore.accountFlow.map { it.highlightScope() }.distinctUntilChanged()
    val documentRepository = DocumentRepository(db.documentDao(), progressScopes,
        removalScope = { credentialStore.getAccount().highlightScope() },
        memoryScope = { credentialStore.getAccount().readerMemoryKey() })
    val progressRepository = ProgressRepository(db.progressDao(),
        scopeProvider = { credentialStore.getAccount().highlightScope() }, scopeFlow = progressScopes)
    val highlightRepository = HighlightRepository(
        db.highlightDao(),
        scopeProvider = { credentialStore.getAccount().highlightScope() },
        scopeFlow = credentialStore.accountFlow.map { it.highlightScope() },
        onChanged = { SyncEnqueuer.enqueue(appContext) },
    )
    val syncStateDao = db.syncStateDao()
    val readiumFactory = ReadiumFactory(appContext)
    val readerPreferencesStore = ReaderPreferencesStore(appContext)

    internal fun readerViewModel(documentId: Long): io.theficos.ereader.ui.reader.ReaderViewModel {
        val account = credentialStore.getAccount()
        val owner = account.highlightScope()
        val memoryKey = account.readerMemoryKey()
        // Basic accounts may share a catalog but use different sync servers. Never change
        // persisted note keys, yet still stop an open reader when its sync principal changes.
        fun liveKey(current: AccountCredentials?): String =
            if (current == account || current.highlightScope() == owner) memoryKey else "account-changed"
        return io.theficos.ereader.ui.reader.ReaderViewModel(
            documentId = documentId,
            docs = documentRepository,
            progress = ProgressRepository(db.progressDao(), scopeProvider = { owner }),
            readium = readiumFactory,
            preferencesStore = readerPreferencesStore,
            bookmarks = memoryBookmarkDao,
            initialOwner = memoryKey,
            onReadingStarted = { hash ->
                if (credentialStore.getAccount().highlightScope() == owner) {
                    val store = queues.store(owner)
                    store.state.value.items.firstOrNull { it.hash == hash }?.let { store.remove(it.id) }
                }
            },
            accountKey = { liveKey(credentialStore.getAccount()) },
            accountChanges = credentialStore.accountFlow.map(::liveKey).distinctUntilChanged(),
            highlightRepository = highlightRepository,
            stats = readingStats.forOwner(account?.detailsOwner()),
            pauseClient = account?.let {
                it.quireServerUrlOrNull()?.let { url ->
                    io.theficos.ereader.data.library.PauseClient(url, opdsHttp.quireHttpFor(account))
                }
            },
            writeScope = appScope,
            enqueueAfterCommit = { SyncEnqueuer.enqueueAfterCommit(appContext) },
        )
    }

    val appThemePreferencesStore = AppThemePreferencesStore(appContext)
    val libraryPreferencesStore = LibraryPreferencesStore(appContext)
    val catalogPreferencesStore = CatalogPreferencesStore(appContext)
    /**
     * A-2: tracks whether the user finished (or deliberately skipped) the
     * first-launch flow. Combined with [credentialStore] presence to pick
     * the navgraph's start destination.
     */
    val welcomePreferencesStore = WelcomePreferencesStore(appContext)
    internal val whatsNewPreferencesStore = WhatsNewPreferencesStore(appContext)

    val syncClient: SyncClient = SyncClient(
        baseUrlProvider = { credentialStore.getAccount()?.quireServerUrlOrNull() },
        okHttp = opdsHttp.quireHttp,
    )
    private val highlightSyncer = HighlightSyncer(
        syncClient, db.highlightSyncDao(), syncStateDao,
        sessionProvider = { credentialStore.getAccount().highlightSession() },
    )
    val syncOrchestrator: SyncOrchestrator = SyncOrchestrator(
        client = syncClient,
        progressDao = db.progressDao(),
        documentRepo = documentRepository,
        syncState = syncStateDao,
        highlights = highlightSyncer,
        sessionProvider = { credentialStore.getAccount().highlightSession() },
    )

    /** The language the app is shown in: the device's when Quire has it, else English. */
    private val appLanguage = { appContext.getString(R.string.settings_app_language_code) }

    val aiClient: AiClient = AiClient(
        baseUrlProvider = { credentialStore.getAccount()?.quireServerUrlOrNull() },
        http = opdsHttp.quireHttp,
        language = appLanguage,
    )
    val insightDao = db.insightDao()

    /**
     * PR-ζ / Lock #16: process-local stash for the catalog → download
     * insight promote handoff. Cleared on AI opt-out toggle (PR-δ owns
     * that hook) and on base-URL change (we observe credentialStore.flow
     * below to invoke clearAll on any baseUrl transition).
     */
    val catalogInsightStash: CatalogInsightStash = CatalogInsightStash()

    internal fun catalogInsightScope(): String? =
        credentialStore.getAccount()?.catalogInsightScope(credentialStore.catalogAccount())

    val catalogSyncRepository: CatalogSyncRepository = CatalogSyncRepository(
        store = credentialStore,
        client = CatalogSyncClient(
            baseUrlProvider = { (credentialStore.getAccount() as? AccountCredentials.Bearer)?.baseUrl },
            http = opdsHttp.quireHttp,
        ),
        onCatalogMerged = { from, into -> db.documentDao().replaceCatalogId(from, into) },
    )

    /** The free catalogs offered when adding one, from the packaged `open-catalogs.json`. */
    val openCatalogs: List<OpenCatalog> by lazy { OpenCatalogs.load(appContext) }

    val libraryClient: LibraryClient = LibraryClient(
        baseUrlProvider = { credentialStore.getAccount()?.quireServerUrlOrNull() },
        http = opdsHttp.quireHttp,
    )

    /**
     * Book-scan: on-device ISBN -> metadata lookup against OpenLibrary. Plain
     * OkHttp, NO account auth — it talks to a third-party host, so it must not
     * reuse the account-authed [opdsHttp] client. Uses the client's own default
     * timeouts.
     */
    val openLibraryClient: OpenLibraryClient = OpenLibraryClient()

    /**
     * Book-scan: process-local handoff of a scanned book's metadata + affinity
     * verdict from the scan screen to the result screen. Mirrors
     * [catalogDetailRegistry]; resets on process death.
     */
    val scanResultRegistry: ScanResultRegistry = ScanResultRegistry()

    /**
     * Process-lifetime scope for fire-and-forget library upload work. A
     * SupervisorJob means a single PUT failure won't cancel sibling
     * launches; cancellation propagates only if the process itself goes
     * away, which is the correct lifetime for this kind of background sync.
     */
    val libraryUploaderScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Background work that outlives any screen, for as long as the process runs. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val notificationPreferencesStore = NotificationPreferencesStore(appContext)
    val notificationFeatures = NotificationFeatures(
        appContext,
        notificationPreferencesStore,
        QuietWhileReading(
            AndroidDoNotDisturb(appContext, notificationPreferencesStore),
            notificationPreferencesStore,
            WorkManagerQuietSafetyNet(appContext),
        ),
        catalogs = credentialStore.catalogs,
        scope = appScope,
    )

    private val readingStatsOwner = credentialStore.accountFlow.map { it?.detailsOwner() }
        .stateIn(appScope, SharingStarted.Eagerly, credentialStore.getAccount()?.detailsOwner())

    val readingStats: ReadingStatsRepository = ReadingStatsRepository(
        dao = db.readingSessionDao(),
        prefs = appContext.getSharedPreferences("reading_stats", Context.MODE_PRIVATE),
        scope = appScope,
        owner = readingStatsOwner,
        progressScopes = progressScopes,
    )

    internal val ratings = io.theficos.ereader.taste.RatingStore(
        appContext, credentialStore.accountFlow, { it.detailsOwner() },
        { account -> LibraryClient({ account.quireServerUrlOrNull() }, opdsHttp.quireHttpFor(account)) },
        appScope,
        deviceOnly = { account ->
            db.librarySyncStateDao().forOwner(account.highlightScope())
                .filter { it.removed || it.readdPending || it.conflictFingerprint != null }
                .mapTo(mutableSetOf()) { it.contentHash }
        },
    )

    val readingActivitySync = ReadingActivitySync(
        repository = readingStats,
        preferences = appContext.getSharedPreferences("reading_activity_sync", Context.MODE_PRIVATE),
        account = credentialStore.accountFlow,
        ownerOf = { it.detailsOwner() },
        clientFor = { account ->
            LibraryClient(baseUrlProvider = { account.quireServerUrlOrNull() }, http = opdsHttp.quireHttpFor(account))
        },
        scope = appScope,
    )

    val librarySyncStates = progressScopes.flatMapLatest { owner ->
        db.librarySyncStateDao().observe(owner).map { rows -> rows.associateBy { it.contentHash } }
    }

    private val libraryMirror = LibraryMirrorSynchronizer(db.documentDao(), db.librarySyncStateDao(),
        appContext.getSharedPreferences("library_mirror", Context.MODE_PRIVATE)) {
        credentialStore.getAccount()?.takeIf { it.quireServerUrlOrNull() != null }?.let { account ->
            LibraryMirrorSession(account.highlightScope(),
                LibraryClient({ account.quireServerUrlOrNull() }, opdsHttp.quireHttpFor(account)),
                isCurrent = { credentialStore.getAccount() == account },
                sendCatalogIds = credentialStore.catalogRevision.value != null)
        }
    }

    val downloadStorage = DownloadStorageBudget(db, booksDir, owner = {
        credentialStore.getAccount()?.takeIf { it.quireServerUrlOrNull() != null }?.let { account ->
            StorageOwner(account.highlightScope(), memoryAccountKey(account.baseUrl, account.subject),
                credentialStore.catalogs.value.associate { it.id to it.name })
        }
    }, active = notificationFeatures::activeBooks)

    private val downloadRestoreMutex = kotlinx.coroutines.sync.Mutex()
    suspend fun restoreDownload(documentId: Long): Boolean = downloadRestoreMutex.withLock {
        withContext(Dispatchers.IO) {
            val account = credentialStore.getAccount()
            val doc = db.documentDao().findById(documentId) ?: return@withContext false
            if (File(doc.localPath).isFile) return@withContext true
            val snapshot = credentialStore.catalogSession()
            val requestedCatalog = credentialStore.catalogs.value.firstOrNull { it.id == doc.catalogId }?.catalog
            val session = snapshot?.let { io.theficos.ereader.auth.CatalogSession(it.catalogs, requestedCatalog ?: it.active, it.account) }
            if (!doc.downloadUrl.startsWith("http")) return@withContext false
            val http = opdsHttp.catalogHttpFor(session)
            val file = BookDownloader(http, booksDir).download(doc.downloadUrl, "${java.util.UUID.randomUUID()}.epub") { _, _ -> }
            try {
                check(credentialStore.getAccount() == account) { "Account changed during download" }
                check(extractIdentity(file).contentHash == doc.contentHash) { "The catalog now serves another edition" }
                if (File(doc.localPath).isFile) { file.delete(); true }
                else if (db.documentDao().attachDownload(doc.id, doc.localPath, file.absolutePath) == 1) true
                else { file.delete(); false }
            } catch (error: Throwable) { file.delete(); throw error }
        }
    }

    suspend fun guestImportPreview(): GuestImportPreview? {
        val account = credentialStore.getAccount()?.takeIf { it.quireServerUrlOrNull() != null } ?: return null
        val owner = account.highlightScope()
        val preview = GuestImportPreview(owner, "${account.subject} · ${account.baseUrl.toHttpUrl().host}",
            db.progressDao().ownedBy("").map { it.documentId },
            db.highlightSyncDao().unowned().map { it.id },
            db.readingSessionDao().unownedHistory().map { it.id })
        return preview.takeIf { credentialStore.getAccount().highlightScope() == owner }
    }

    suspend fun importGuestData(preview: GuestImportPreview, choices: GuestImportChoices) {
        val account = credentialStore.getAccount() ?: error("Account changed")
        check(account.highlightScope() == preview.ownerScope) { "Account changed" }
        if (choices.progress) db.progressDao().importGuest(preview.ownerScope, preview.progressDocumentIds)
        if (choices.highlights) highlightSyncer.importGuest(preview.highlightIds, preview.ownerScope)
        if (choices.history) account.detailsOwner()?.let { db.readingSessionDao().importHistory(preview.sessionIds, it) }
        check(credentialStore.getAccount().highlightScope() == preview.ownerScope) { "Account changed" }
        SyncEnqueuer.enqueue(appContext)
        readingActivitySync.refresh()
    }

    suspend fun readdToSharedLibrary(documentId: Long) {
        val account = credentialStore.getAccount() ?: return
        val hash = documentRepository.findById(documentId)?.identity?.contentHash ?: return
        db.librarySyncStateDao().requestReadd(account.highlightScope(), hash)
        LibraryMirrorPushScheduler.enqueueAfterLibraryChange(appContext)
    }

    val libraryUploader = LibraryUploader(libraryUploaderScope, libraryMirror::runOnce)

    /**
     * Phase-0 / A-3: ingest pipeline for share-sheet + `+ Import` button.
     * Constructed after [documentRepository], [libraryUploader], and
     * [booksDir] so it can reuse the same physical book directory and
     * upload pump the catalog download path uses — sideloaded rows behave
     * identically to OPDS-downloaded rows post-insert.
     */
    val sideloadImporter: SideloadImporter = SideloadImporter(
        documentRepository = documentRepository,
        libraryUploader = libraryUploader,
        booksDir = booksDir,
        contentResolver = appContext.contentResolver,
        uploaderScope = libraryUploaderScope,
        onSuccessfulImport = {
            // Catalog-download parity: a returning user may have
            // server-side progress for this identity that an earlier pull
            // dropped (no local doc to attach to). Resetting the cursor +
            // expedited enqueue lets the next pull re-attach from epoch 0.
            runCatching { syncStateDao.clearAll() }
            runCatching {
                SyncEnqueuer.enqueue(appContext, expedited = true, replaceExisting = true)
            }
            // Wire the freshly-imported book into the library-mirror push
            // path right away instead of waiting for the next periodic
            // run. The scheduler coalesces concurrent enqueues, so this
            // is safe to call alongside the periodic worker.
            runCatching { LibraryMirrorPushScheduler.enqueueAfterLibraryChange(appContext) }
        },
    )

    /** A hosted-books screen owns one captured account until it is disposed. */
    fun hostedBooksRepository(): io.theficos.ereader.data.library.hosted.HostedBooksRepository? {
        val account = credentialStore.getAccount() ?: return null
        val base = account.quireServerUrlOrNull() ?: return null
        val session = account.highlightSession() ?: return null
        fun current() = credentialStore.getAccount() == account
        return io.theficos.ereader.data.library.hosted.HostedBooksRepository(
            client = io.theficos.ereader.data.library.hosted.HostedBooksClient(base, opdsHttp.quireHttpFor(account)),
            temporaryDirectory = File(appContext.cacheDir, "hosted-books"),
            isCurrentAccount = ::current,
            findByContentHash = { hash -> db.documentDao().findByContentHash(hash)?.id },
            contentHash = { file -> io.theficos.ereader.core.identity.contentHash(file) },
            importEpub = { file ->
                check(current()) { "Account changed" }
                when (val result = sideloadImporter.import(Uri.fromFile(file), appContext.getString(R.string.hosted_unnamed_book))) {
                    is SideloadResult.Imported -> result.documentId
                    is SideloadResult.AlreadyImported -> result.documentId
                    is SideloadResult.Failed -> throw java.io.IOException("Hosted EPUB could not be imported")
                }
            },
            restoreProgress = { hash ->
                check(current()) { "Account changed" }
                when (val result = syncClient.pullProgress(session, java.time.Instant.EPOCH.toString())) {
                    is io.theficos.ereader.data.sync.SyncResult.Success -> {
                        check(current()) { "Account changed" }
                        syncOrchestrator.applyProgressItems(result.value.items.filter { it.document.contentHash == hash }, session.scope)
                    }
                    else -> throw java.io.IOException("Book kept; reading position could not be restored yet")
                }
            },
        )
    }

    /**
     * PDF to EPUB on the account's Quire server. The converted EPUB goes through [sideloadImporter]
     * like any shared file, which also spots a book already in the library.
     */
    val conversionRepository: ConversionRepository = ConversionRepository(
        client = ConvertClient(
            baseUrlProvider = { credentialStore.getAccount()?.quireServerUrlOrNull() },
            http = opdsHttp.quireHttp,
        ),
        dao = db.conversionJobDao(),
        documents = db.documentDao(),
        owner = { credentialStore.getAccount()?.detailsOwner() },
        ownerFlow = credentialStore.accountFlow.map { it?.detailsOwner() },
        // Out of backups: a copy of a PDF only matters to the conversion on this device.
        sourceDir = File(appContext.noBackupFilesDir, "conversions"),
        downloadDir = File(appContext.cacheDir, "conversions"),
        importEpub = { epub, title ->
            when (val result = sideloadImporter.import(Uri.fromFile(epub), title)) {
                is SideloadResult.Imported -> ImportOutcome.Saved(result.documentId)
                is SideloadResult.AlreadyImported -> ImportOutcome.Saved(result.documentId)
                is SideloadResult.Failed ->
                    if (result.reason == SideloadFailure.InvalidEpub) ImportOutcome.Invalid else ImportOutcome.Failed
            }
        },
        onReady = { id, title -> io.theficos.ereader.notify.Notifier.showConversionReady(appContext, id, title) },
        wake = { ConversionScheduler.now(appContext) },
        metered = { appContext.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered },
    )

    /** The default network, shared by everything that waits for one. */
    private val network: StateFlow<Pair<Network, NetworkCapabilities>?> =
        defaultNetwork(appContext).stateIn(libraryUploaderScope, SharingStarted.Eagerly, null)

    val aiRepository: AiRepository = AiRepository(
        client = aiClient,
        insightDao = insightDao,
        appLanguage = appLanguage,
        // PR-γ (Bundle 3): best-effort preflight collaborators for
        // refreshProfile(). Adapted to the decoupling interfaces so
        // `:data:ai` never has to depend on `:data:sync` / `:data:library`.
        syncRunner = {
            syncOrchestrator.runOnce() is io.theficos.ereader.data.sync.SyncResult.Success
        },
        libraryRunner = {
            val result = libraryUploader.runOnce()
            !result.abortedOnAuth && result.succeeded == result.attempted
        },
    )

    /**
     * PR-η: orchestrates `/ai/v1/insights/sync` against the local cache.
     * Fired on app start (post-upload), after every promote success, after
     * /library/v1/items uploads, and on the Settings "Refresh insights"
     * button. Uses the same long-lived scope as the library uploader so
     * fire-and-forget triggers survive Activity tear-down.
     */
    val insightSyncRepository: InsightSyncRepository = InsightSyncRepository(
        client = aiClient,
        dao = insightDao,
        aiRepo = aiRepository,
        scope = libraryUploaderScope,
    )

    /** The Statistics screen's last library figures, kept for the life of the process. */
    val libraryStatsCache = LibraryStatsCache()

    /**
     * PR-γ: factory for the Library Insights screen ViewModel. Hosts a
     * `StateFlow<Boolean>` adapter over `aiRepository.preferences.aiEnabled`
     * so the VM's gating-flow contract stays a plain `StateFlow<Boolean>`
     * (rather than re-deriving inside the VM).
     */
    val aiEnabledFlow: StateFlow<Boolean> = aiRepository.preferences
        .map { it?.aiEnabled == true }
        .stateIn(
            scope = libraryUploaderScope,
            started = SharingStarted.Eagerly,
            initialValue = false,
        )

    /** The limits while "Think it through" on highlights is offered, else null. */
    val highlightsDiscussLimits: StateFlow<DiscussLimits?> = aiRepository.highlightsDiscussLimits
        .stateIn(libraryUploaderScope, SharingStarted.Eagerly, null)

    val libraryInsightsViewModelFactory: LibraryInsightsViewModelFactory =
        LibraryInsightsViewModelFactory(
            ai = aiRepository,
            libraryClient = libraryClient,
            progressDao = db.progressDao(),
            progressScope = { credentialStore.getAccount().highlightScope() },
            aiConfigFlow = aiRepository.config,
            aiEnabledFlow = aiEnabledFlow,
        )

    private val bookCoverSync = BookCoverSync(
        appContext.getSharedPreferences("book_cover_sync", Context.MODE_PRIVATE),
        initiallyVisible = false,
        connected = { network.value != null },
    )

    fun showArtwork(visible: Boolean) = bookCoverSync.setVisible(visible)

    /** Found and tidied book details and covers, kept beside each library book. */
    val bookDetailsRepository: BookDetailsRepository = BookDetailsRepository(
        client = aiClient,
        ai = aiRepository,
        documents = documentRepository,
        dao = db.bookDetailsDao(),
        coversDir = booksDir,
        // Open Library is a third party: no account login on this client.
        openLibraryHttp = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build(),
        showTidied = libraryPreferencesStore.flow
            .map { it.tidyDetails }
            .stateIn(libraryUploaderScope, SharingStarted.Eagerly, libraryPreferencesStore.flow.value.tidyDetails),
        owner = credentialStore.accountFlow.map { it?.detailsOwner() },
        unmetered = network
            .map { it?.second?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true }
            .stateIn(libraryUploaderScope, SharingStarted.Eagerly, false),
        prefs = appContext.getSharedPreferences("book_details", Context.MODE_PRIVATE),
        scope = libraryUploaderScope,
        coverSync = bookCoverSync,
    )

    internal val taste by lazy {
        io.theficos.ereader.taste.TasteRepository(
            appScope, documentRepository.observeLibrary(), bookDetailsRepository.shown,
            readingStats, readingActivitySync, ratings,
            notes = { owner ->
                db.highlightDao().observeNotebook(owner).map { rows -> rows.groupingBy { it.contentHash }.eachCount() }
            },
            progress = db.readingSessionDao()::observeBookProgress,
            owners = credentialStore.accountFlow.map { it?.detailsOwner() to it.highlightScope() },
        )
    }

    val bookDetailViewModelFactory: BookDetailViewModelFactory = BookDetailViewModelFactory(
        documents = documentRepository,
        progress = progressRepository,
        ai = aiRepository,
        details = bookDetailsRepository,
        openOpfBytes = ::readOpfBytes,
        readingStats = readingStats,
    )

    val insightAuditViewModelFactory: InsightAuditViewModelFactory =
        InsightAuditViewModelFactory(
            documents = documentRepository,
            ai = aiRepository,
        )

    val catalogDetailRegistry: CatalogDetailRegistry = CatalogDetailRegistry()

    val catalogDetailViewModelFactory: CatalogDetailViewModelFactory =
        CatalogDetailViewModelFactory(
            ai = AiRepositoryAdapter(aiRepository),
            registry = catalogDetailRegistry,
            insightStash = catalogInsightStash,
            subjectProvider = ::catalogInsightScope,
            // When the user opens catalog detail for a book they already own,
            // resolve to the library-side identity so the insight cache hits
            // the same `book_insights` row the reader/library detail uses
            // (no PR-ζ promote needed — promote only fires on fresh download).
            localIdentityResolver = { href ->
                documentRepository.findByDownloadUrl(href)?.identity?.takeIf { id ->
                    id.metadataId != null || id.contentHash != null
                }
            },
        )

    /**
     * Restore-after-reinstall use case (Tasks 1–4). Assembles
     * [RestoreInProgressUseCase] with the real OPDS/sync/library/Room
     * collaborators. Unlike the catalog download path this deliberately
     * does NOT re-upload to /library/v1/items: the server mirror already
     * holds the row we joined on, so a re-upload would be redundant.
     *
     * A failed mirror or progress read produces a retry or sign-in result.
     * Individual book failures still allow the remaining downloads to finish.
     */
    fun restoreInProgressUseCase(): RestoreInProgressUseCase {
        val account = credentialStore.getAccount()
        val session = account.highlightSession()
        val boundLibrary = account?.let { LibraryClient({ it.quireServerUrlOrNull() }, opdsHttp.quireHttpFor(it)) }
        fun isCurrent() = credentialStore.getAccount() == account
        return RestoreInProgressUseCase(
        fetchLibraryItems = {
            boundLibrary?.listAllItems(
                onTruncated = { n -> android.util.Log.w("Restore", "library mirror truncated at $n items") },
            )?.takeIf { isCurrent() } ?: emptyList()
        },
        fetchInProgress = {
            when (val res = session?.let { syncClient.pullProgress(it, java.time.Instant.EPOCH.toString()) }) {
                is io.theficos.ereader.data.sync.SyncResult.Success -> {
                    check(isCurrent())
                    res.value.items
                }
                null, io.theficos.ereader.data.sync.SyncResult.Unauthorized -> throw RestoreLoginRequired()
                else -> throw java.io.IOException("Progress unavailable")
            }
        },
        isPresent = { identity ->
            val saved = documentRepository.findEdition(requireNotNull(identity.contentHash), identity.identityHashVersion)
            if (saved == null && documentRepository.findByIdentity(identity) != null) throw EditionChanged()
            saved != null && File(saved.localPath).isFile
        },
        downloadAndInsert = { c ->
            // Keep identity extraction and OPF parsing off the main thread
            // even if the use case is invoked directly from a view model.
            withContext(Dispatchers.IO) {
                check(isCurrent()) { "Account changed during restore" }
                val fileName = "${java.util.UUID.randomUUID()}.epub"
                val file = bookDownloader.download(c.opdsHref, fileName) { _, _ -> }
                val coverFile: java.io.File? = null
                // If identity extraction / OPF read / insert throws after the bytes
                // landed, delete the temp file before rethrowing so a re-run (this
                // feature is explicitly re-runnable) doesn't accumulate orphans.
                try {
                    check(isCurrent()) { "Account changed during restore" }
                    val identity = extractIdentity(file)
                    val hash = requireNotNull(identity.contentHash)
                    if (hash != c.identity.contentHash || identity.identityHashVersion != c.identity.identityHashVersion) {
                        throw EditionChanged()
                    }
                    val prior = documentRepository.findEdition(hash, identity.identityHashVersion)
                    if (prior != null) {
                        if (File(prior.localPath).isFile) throw EditionAlreadyPresent()
                        check(db.documentDao().attachDownload(prior.id, prior.localPath, file.absolutePath) == 1)
                    } else {
                        if (documentRepository.findByIdentity(identity) != null) throw EditionChanged()
                        val opf = readOpfBundle(file, fallbackTitle = c.title)
                        documentRepository.insert(
                            identity = identity,
                            title = c.title,
                            author = c.authors.firstOrNull(),
                            downloadUrl = c.opdsHref,
                            localPath = file.absolutePath,
                            catalogId = c.catalogId,
                            coverPath = coverFile?.absolutePath,
                            downloadedAt = System.currentTimeMillis(),
                            seriesName = opf.seriesName,
                            seriesIndex = opf.seriesPosition?.toDouble(),
                        )
                    }
                } catch (t: Throwable) {
                    file.delete()
                    coverFile?.delete()
                    throw t
                }
            }
        },
        applyPositions = { items ->
            check(isCurrent() && session != null)
            syncOrchestrator.applyProgressItems(items, session.scope)
        },
        )
    }

    /**
     * Entry point for the "Restore in-progress books" action. Runs the whole use case
     * off the main thread: its network pulls (library mirror + progress) and Room reads
     * otherwise execute on the caller's viewModelScope (Main) and throw
     * NetworkOnMainThreadException. downloadAndInsert already has its own IO context; the
     * nested withContext is harmless.
     */
    suspend fun runRestoreInProgress(onProgress: (Int, Int) -> Unit): RestoreSummary =
        withContext(Dispatchers.IO) { restoreInProgressUseCase().run(onProgress) }

    fun legacyHighlightScopeFor(
        priorAccount: AccountCredentials?,
        native: AccountCredentials.Bearer,
        legacyCalibreUserId: String?,
    ): String? = priorAccount.previousHighlightScope(native, legacyCalibreUserId)

    private suspend fun migrateHighlights(account: AccountCredentials.Bearer) {
        val previous = account.previousHighlightScopes
        if (previous.isEmpty()) return
        highlightSyncer.moveOwnership(previous, account.highlightScope())
        syncOrchestrator.moveOwnership(previous, account.highlightScope())
        credentialStore.completeHighlightMigration(account, previous)
        SyncEnqueuer.enqueue(appContext)
    }

    /**
     * Before saved catalogs a catalog-only device was signed in as its catalog, and its highlights
     * and reading-pause notes were kept under that sign-in. They belong to the device now.
     */
    private suspend fun releaseLegacyCatalogOwner() {
        val legacy = credentialStore.legacyCatalogOwner() ?: return
        highlightSyncer.releaseOwnership(legacy.highlightScope())
        memoryBookmarkDao.moveAccount(memoryAccountKey(legacy.baseUrl, legacy.subject), DEVICE_MEMORY_KEY)
        credentialStore.forgetLegacyCatalogOwner()
    }

    private suspend fun readOpfBytes(doc: Document): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            java.util.zip.ZipFile(doc.localPath).use { zip ->
                val container = zip.getEntry("META-INF/container.xml") ?: return@use null
                val containerXml = zip.getInputStream(container).readBytes().decodeToString()
                val opfPath = Regex("""full-path="([^"]+)"""")
                    .find(containerXml)?.groupValues?.get(1)
                    ?: return@use null
                val opfEntry = zip.getEntry(opfPath) ?: return@use null
                zip.getInputStream(opfEntry).readBytes()
            }
        }.getOrNull()
    }

    init {
        appScope.launch {
            network.connections().collect {
                ratings.refresh()
                readingActivitySync.refresh()
                bookCoverSync.refresh()
            }
        }
        SyncDependencies.holder = SyncDependencies.Holder(syncOrchestrator)
        // Phase-0 / A-3: clean up any `*.epub.part` files leaked by an
        // import that was killed mid-copy (process death between
        // openInputStream and renameTo). Cheap, best-effort, silent.
        // Then, once per install, give books imported before covers were
        // extracted their cover from the EPUB already on disk (no network).
        libraryUploaderScope.launch {
            sideloadImporter.sweepStaleParts()
            runCatching {
                sideloadImporter.backfillCoversOnce(
                    appContext.getSharedPreferences("sideload_prefs", Context.MODE_PRIVATE),
                )
            }.onFailure { android.util.Log.w("AppContainer", "sideload cover backfill failed", it) }
        }
        // Phase 0 / A-4: wire the library-mirror push worker's DI before
        // any WorkManager run can fire. Same pattern as SyncDependencies
        // above. Both worker and foreground uploads share the same account-bound synchronizer.
        LibraryMirrorPushDependencies.holder = LibraryMirrorPushDependencies.Holder(libraryMirror::runOnce)
        ConversionDependencies.holder = ConversionDependencies.Holder(conversionRepository) {
            appContext.getString(R.string.convert_notification)
        }
        // Signing out forgets the account's PDF conversions; another account's wait for it a few days.
        libraryUploaderScope.launch {
            var signedIn: String? = null
            credentialStore.accountFlow.map { it?.detailsOwner() }.distinctUntilChanged().collect { owner ->
                val left = signedIn
                signedIn = owner
                if (owner == null && left != null) {
                    runCatching { conversionRepository.forgetOwner(left) }
                        .onFailure { android.util.Log.w("AppContainer", "Couldn't forget PDF conversions", it) }
                }
            }
        }
        // Once per launch, follow the server if it has moved to another address.
        libraryUploaderScope.launch {
            try {
                ServerAddressFollower(
                    credentialStore,
                    ConnectServerViewModel.defaultOnboardingClient(),
                    memoryBookmarkDao::moveAccount,
                    conversionRepository::moveOwner,
                ).follow()
            } catch (e: android.database.SQLException) {
                android.util.Log.w("AppContainer", "Couldn't follow the server address", e)
            }
        }
        libraryUploaderScope.launch {
            runCatching { releaseLegacyCatalogOwner() }
                .onFailure { android.util.Log.w("AppContainer", "Couldn't move the old catalog's highlights to the device", it) }
            credentialStore.accountFlow.collectLatest { account ->
                aiRepository.forget()
                if (account == null) return@collectLatest
                if (account is AccountCredentials.Bearer) {
                    try {
                        migrateHighlights(account)
                    } catch (e: android.database.SQLException) {
                        android.util.Log.w("AppContainer", "Couldn't transfer account ownership", e)
                    }
                }
                if (credentialStore.getAccount() != account) return@collectLatest
                kotlinx.coroutines.coroutineScope {
                    if (account is AccountCredentials.Bearer) launch { catalogSyncRepository.pull() }
                    launch {
                        aiRepository.refresh()
                        network.map { it?.second?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }
                            .distinctUntilChanged().collect { online ->
                                if (online && aiRepository.config.value == null) aiRepository.refresh()
                            }
                    }
                    account.detailsOwner()?.let { owner ->
                        launch {
                            val client = AiClient({ account.quireServerUrlOrNull() }, opdsHttp.quireHttpFor(account), language = appLanguage)
                            bookCoverSync.follow(owner, client)
                        }
                    }
                }
            }
        }
        // Quietly fill in missing book details and covers, once per book, while AI is on and on Wi-Fi.
        libraryUploaderScope.launch { bookDetailsRepository.followLibrary() }
        libraryUploaderScope.launch { bookDetailsRepository.followSharedCovers() }
        // Discard queued promotions when either connection changes ownership.
        libraryUploaderScope.launch {
            var seen = catalogInsightScope()
            combine(credentialStore.accountFlow, credentialStore.activeCatalog) { account, active ->
                account?.catalogInsightScope(active?.catalog)
            }.collect { next ->
                if (next != seen) {
                    seen = next
                    catalogInsightStash.clearAll()
                }
            }
        }
    }
}

class BookDetailViewModelFactory(
    private val documents: DocumentRepository,
    private val progress: ProgressRepository,
    private val ai: AiRepository,
    private val details: BookDetailsRepository,
    private val openOpfBytes: suspend (Document) -> ByteArray?,
    private val readingStats: ReadingStatsRepository,
) {
    fun create(documentId: Long) = BookDetailViewModel(
        documentId = documentId,
        documents = documents,
        progress = progress,
        ai = ai,
        details = details,
        openOpfBytes = openOpfBytes,
        readingStats = readingStats,
    )
}

class InsightAuditViewModelFactory(
    private val documents: DocumentRepository,
    private val ai: AiRepository,
) {
    fun create(documentId: Long) = InsightAuditViewModel(
        documentId = documentId,
        source = AppInsightAuditSource(documents = documents, ai = ai),
    )
}

class CatalogDetailViewModelFactory(
    private val ai: CatalogAiPort,
    private val registry: CatalogDetailRegistry,
    private val insightStash: CatalogInsightStash? = null,
    private val subjectProvider: () -> String? = { null },
    /** Maps an OPDS `epubDownloadHref` to the LIBRARY identity when the
     *  user already owns the book, else returns null. */
    private val localIdentityResolver: suspend (String) -> DocumentIdentity? = { null },
) {
    /**
     * Look up the [OpdsPublication] by nav key and build the viewmodel.
     * Returns null if the key is unknown (typically because the process
     * died and the in-memory registry was reset). Callers render a
     * graceful fallback in that case.
     */
    fun create(key: String): CatalogDetailViewModel? {
        val pub = registry.get(key) ?: return null
        return CatalogDetailViewModel(
            publication = pub,
            ai = ai,
            insightStash = insightStash,
            subjectProvider = subjectProvider,
            localIdentityResolver = localIdentityResolver,
        )
    }
}

class LibraryInsightsViewModelFactory(
    private val ai: AiRepository,
    private val libraryClient: LibraryClient,
    private val progressDao: ProgressDao,
    private val progressScope: () -> String,
    private val aiConfigFlow: StateFlow<io.theficos.ereader.data.ai.AiConfig?>,
    private val aiEnabledFlow: StateFlow<Boolean>,
) {
    fun create() = LibraryInsightsViewModel(
        ai = ai,
        libraryClient = libraryClient,
        latestProgress = { progressDao.maxUpdatedAt(progressScope()) },
        aiConfigFlow = aiConfigFlow,
        aiEnabledFlow = aiEnabledFlow,
    )
}
