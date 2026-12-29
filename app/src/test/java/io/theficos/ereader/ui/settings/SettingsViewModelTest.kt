package io.theficos.ereader.ui.settings

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.auth.CalibreCredentialStore
import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.di.highlightScope
import io.theficos.ereader.data.local.db.DocumentEntity
import io.theficos.ereader.data.local.db.insightSyncKey
import io.theficos.ereader.data.local.db.progressSyncKey
import io.theficos.ereader.data.local.db.SyncStateEntity
import kotlinx.coroutines.flow.first
import io.theficos.ereader.data.ai.AiClient
import io.theficos.ereader.data.ai.AiRepository
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.domain.restore.RestoreSummary
import io.theficos.ereader.reader.ReaderPreferencesStore
import io.theficos.ereader.ui.catalog.FakeAndroidKeyStore
import io.theficos.ereader.ui.theme.AppTheme
import io.theficos.ereader.ui.theme.AppThemePreferencesStore
import io.theficos.ereader.ui.theme.ThemeFamily
import io.theficos.ereader.ui.theme.ThemeMode
import io.theficos.ereader.ui.library.LibraryPreferencesStore
import io.theficos.ereader.ui.onboarding.PairingCode
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class SettingsViewModelTest {
    private lateinit var context: Context
    private lateinit var db: EReaderDatabase
    private lateinit var booksDir: File
    private lateinit var store: CalibreCredentialStore
    private lateinit var aiRepository: AiRepository
    private val viewModels = mutableListOf<SettingsViewModel>()

    @Before fun setUp() {
        FakeAndroidKeyStore.setup()
        Dispatchers.setMain(StandardTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        // Open now, on the test thread. Left to a Room worker, the open can deadlock
        // with tearDown's close() when the test ends first.
        db.openHelper.writableDatabase
        booksDir = File.createTempFile("books", "").apply { delete(); mkdirs() }
        store = CalibreCredentialStore(context)
        store.clear()
        // AiClient with a null baseUrl never makes a network call; the VM's
        // init refresh()/fetchHealth() both swallow the resulting error.
        aiRepository = AiRepository(
            client = AiClient(baseUrlProvider = { null }, http = OkHttpClient(), language = { "en" }),
            insightDao = db.insightDao(),
            appLanguage = { "en" },
        )
    }

    @After fun tearDown() {
        try {
            runTest {
                viewModels.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
            }
        } finally {
            try {
                if (::db.isInitialized) db.close()
            } finally {
                try {
                    if (::booksDir.isInitialized) booksDir.deleteRecursively()
                } finally {
                    Dispatchers.resetMain()
                }
            }
        }
    }

    private fun buildVm(
        restoreInProgress: (suspend ((Int, Int) -> Unit) -> RestoreSummary)?,
        preview: suspend () -> GuestImportPreview? = { null },
        storageBudget: DownloadStorageBudget? = null,
        requestPairing: suspend (AccountCredentials.Bearer) -> PairingCode? = { null },
        elapsedMs: () -> Long = { 0L },
        importData: suspend (GuestImportPreview, GuestImportChoices) -> Unit = { _, _ -> },
    ): SettingsViewModel =
        SettingsViewModel(
            store = store,
            readerStore = ReaderPreferencesStore(context),
            appThemeStore = AppThemePreferencesStore(context),
            syncStateDao = db.syncStateDao(),
            booksDir = booksDir,
            aiRepository = aiRepository,
            insightSyncRepository = null,
            insightDao = db.insightDao(),
            restoreInProgress = restoreInProgress,
            libraryPreferencesStore = LibraryPreferencesStore(context),
            loadGuestPreview = preview,
            importGuestData = importData,
            storageBudget = storageBudget,
            requestPairing = requestPairing,
            elapsedMs = elapsedMs,
        ).also { viewModels += it }

    /** A view model with no restore hook, for tests that don't exercise restore. */
    private fun newViewModel(): SettingsViewModel = buildVm(restoreInProgress = null)

    @Test fun `app theme changes persist without changing reader preferences`() = runTest {
        val readerStore = ReaderPreferencesStore(context)
        val before = readerStore.flow.value
        val vm = newViewModel()

        val aegean = AppTheme(mode = ThemeMode.DARK, family = ThemeFamily.AEGEAN)
        vm.setAppThemeMode(ThemeMode.DARK)
        vm.setAppThemeFamily(ThemeFamily.AEGEAN)

        assertThat(vm.appTheme.value).isEqualTo(aegean)
        assertThat(AppThemePreferencesStore(context).flow.value).isEqualTo(aegean)
        assertThat(ReaderPreferencesStore(context).flow.value).isEqualTo(before)
    }

    @Test fun `restoreInProgressBooks emits RestoreFinished with summary`() = runTest {
        store.saveBasicAccount(baseUrl = "https://books.example.com", username = "alice", password = "pw")
        val summary = RestoreSummary(
            requested = 2,
            downloaded = 2,
            skippedExisting = 0,
            skippedUnfetchable = 0,
            failed = 0,
        )
        val vm = buildVm(restoreInProgress = { _ -> summary })

        val events = mutableListOf<SettingsEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        vm.restoreInProgressBooks()
        advanceUntilIdle()

        assertThat(events).contains(SettingsEvent.RestoreFinished(summary))
        assertThat(vm.restoreRunning.value).isFalse()
        assertThat(vm.isConnected.value).isTrue()
    }

    @Test fun `restoreInProgressBooks surfaces per-book progress and clears it on completion`() = runTest {
        store.saveBasicAccount(baseUrl = "https://books.example.com", username = "alice", password = "pw")
        val summary = RestoreSummary(
            requested = 2,
            downloaded = 2,
            skippedExisting = 0,
            skippedUnfetchable = 0,
            failed = 0,
        )
        val vm = buildVm(
            restoreInProgress = { onProgress ->
                onProgress(1, 2)
                onProgress(2, 2)
                summary
            },
        )

        val events = mutableListOf<SettingsEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        vm.restoreInProgressBooks()
        advanceUntilIdle()

        assertThat(events).contains(SettingsEvent.RestoreFinished(summary))
        // finally clears progress after the run completes.
        assertThat(vm.restoreProgress.value).isNull()
        assertThat(vm.restoreRunning.value).isFalse()
    }

    @Test fun `restoreInProgressBooks emits RestoreFailed when the use case throws`() = runTest {
        store.saveBasicAccount(baseUrl = "https://books.example.com", username = "alice", password = "pw")
        val vm = buildVm(restoreInProgress = { _ -> throw IOException("boom") })

        val events = mutableListOf<SettingsEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        vm.restoreInProgressBooks()
        advanceUntilIdle()

        assertThat(events).contains(SettingsEvent.RestoreFailed(uiText(R.string.common_network_error)))
        assertThat(vm.restoreRunning.value).isFalse()
    }

    @Test fun `isConnected is false when no account configured`() = runTest {
        val vm = buildVm(restoreInProgress = { _ -> error("should not run") })
        advanceUntilIdle()
        assertThat(vm.isConnected.value).isFalse()
    }

    // ---------- catalogs ----------

    @Test fun `a device with only catalogs reports no sync credentials and cannot restore`() = runTest {
        store.saveCatalog(catalogEntry("https://kavita.example/api/opds/KEY"))
        val vm = newViewModel()
        advanceUntilIdle()
        assertThat(vm.sync.value.hasCredentials).isFalse()
        // Restore reads the quinio-server library mirror, which a catalog alone cannot reach.
        assertThat(vm.isConnected.value).isFalse()
    }

    @Test fun `isConnected is true for a server-backed account`() = runTest {
        store.saveBasicAccount("https://books.example.com", "alice", "pw")
        val vm = newViewModel()
        advanceUntilIdle()
        assertThat(vm.isConnected.value).isTrue()
    }

    @Test fun `the legacy sign-in form edits the legacy sign-in only`() = runTest {
        store.saveBasicAccount("https://calibre.example", "alice", "pw")
        val vm = newViewModel()
        assertThat(vm.calibre.value.baseUrl).isEqualTo("https://calibre.example")
        vm.onPasswordChange("new-password")
        vm.onQuireServerUrlChange("not a url")
        vm.saveCalibre()
        assertThat(vm.calibre.value.error).isNotNull()
        assertThat((store.getAccount() as AccountCredentials.Basic).password).isEqualTo("pw")

        vm.onQuireServerUrlChange("")
        vm.saveCalibre()
        advanceUntilIdle()
        assertThat((store.getAccount() as AccountCredentials.Basic).password).isEqualTo("new-password")
        assertThat(store.catalogAccount()?.password).isEqualTo("new-password")
    }

    @Test fun `the legacy form cannot turn a Quinio account into a Calibre-Web sign-in`() = runTest {
        store.saveBearerAccount("https://quire.example", "alice@example.com", "quire-token")
        val vm = newViewModel()
        assertThat(vm.calibre.value.saved).isFalse()
        vm.onBaseUrlChange("https://books.example/calibre/")
        vm.onUsernameChange("reader")
        vm.onPasswordChange("catalog-password")
        vm.saveCalibre()
        advanceUntilIdle()

        assertThat(store.getAccount()).isInstanceOf(AccountCredentials.Bearer::class.java)
        assertThat(store.catalogs.value).isEmpty()
    }

    @Test fun `signing out keeps the catalogs or removes them`() = runTest {
        store.saveBearerAccount("https://quire.example", "alice@example.com", "quire-token")
        val kept = catalogEntry("https://feed.example/opds")
        store.saveCatalog(kept)
        val vm = newViewModel()
        advanceUntilIdle()
        assertThat(vm.isConnected.value).isTrue()

        vm.signOut(keepCatalogs = true)
        advanceUntilIdle()
        assertThat(store.getAccount()).isNull()
        assertThat(store.catalogs.value.map { it.id }).containsExactly(kept.id)
        assertThat(vm.isConnected.value).isFalse()

        store.saveBearerAccount("https://quire.example", "alice@example.com", "quire-token")
        vm.signOut(keepCatalogs = false)
        advanceUntilIdle()
        assertThat(store.getAccount()).isNull()
        assertThat(store.catalogs.value).isEmpty()
    }

    private fun catalogEntry(url: String) =
        SavedCatalog(SavedCatalog.newId(), SavedCatalog.defaultName(url), AccountCredentials.OpdsOnly(url))
    @Test fun `guest preview transfers only explicitly selected categories`() = runTest {
        val preview = GuestImportPreview("owner", "reader · server", listOf(1), listOf("quote"), listOf(2))
        var received: GuestImportChoices? = null
        val vm = buildVm(null, { preview }) { actual, choices ->
            assertThat(actual).isEqualTo(preview)
            received = choices
        }
        vm.previewGuestImport()
        advanceUntilIdle()
        assertThat(vm.guestImport.value.preview).isEqualTo(preview)
        assertThat(received).isNull()
        val selection = GuestImportChoices(progress = true, highlights = false, history = false)
        vm.importGuest(selection)
        advanceUntilIdle()
        assertThat(received).isEqualTo(selection)
        assertThat(vm.guestImport.value.preview).isNull()
    }

    @Test fun `switching accounts discards an open guest preview before confirmation`() = runTest {
        store.saveBasicAccount("https://one.example", "one", "pw")
        var imported = false
        val vm = buildVm(null, { GuestImportPreview("one", "one", listOf(1), emptyList(), emptyList()) }) { _, _ -> imported = true }
        advanceUntilIdle()
        vm.previewGuestImport()
        advanceUntilIdle()
        store.saveBasicAccount("https://two.example", "two", "pw")
        advanceUntilIdle()
        vm.importGuest(GuestImportChoices(true, false, false))
        advanceUntilIdle()
        assertThat(vm.guestImport.value.preview).isNull()
        assertThat(imported).isFalse()
    }

    @Test fun `progress time observes the active account and delayed completion`() = runTest {
        store.saveBasicAccount("https://one.example", "one", "pw")
        val key = progressSyncKey(store.getAccount().highlightScope())
        db.syncStateDao().set(SyncStateEntity(key, 1234L))
        val vm = newViewModel()
        vm.sync.first { it.lastSyncedAtMs == 1234L }
        store.saveBasicAccount("https://two.example", "two", "pw")
        vm.sync.first { it.lastSyncedAtMs == null }
        val next = progressSyncKey(store.getAccount().highlightScope())
        db.syncStateDao().set(SyncStateEntity(next, 5678L))
        vm.sync.first { it.lastSyncedAtMs == 5678L }
        store.saveBasicAccount("https://one.example", "one", "pw")
        vm.sync.first { it.lastSyncedAtMs == 1234L }
        Unit
    }

    @Test fun `a restore that ends while another tab is open is reported once on return`() = runTest {
        val summary = RestoreSummary(1, 1, 0, 0, 0)
        val vm = buildVm(restoreInProgress = { _ -> summary })
        vm.restoreInProgressBooks()
        advanceUntilIdle()

        val first = mutableListOf<SettingsEvent>()
        val visit = launch { vm.events.collect { first += it } }
        advanceUntilIdle()
        visit.cancelAndJoin()
        val second = mutableListOf<SettingsEvent>()
        backgroundScope.launch { vm.events.collect { second += it } }
        advanceUntilIdle()

        assertThat(first).containsExactly(SettingsEvent.RestoreFinished(summary))
        assertThat(second).isEmpty()
    }

    @Test fun `a finished guest import names what was moved`() = runTest {
        val vm = buildVm(null, { GuestImportPreview("owner", "reader", listOf(1, 2), listOf("quote"), listOf(3)) })
        vm.previewGuestImport()
        advanceUntilIdle()
        vm.importGuest(GuestImportChoices(progress = true, highlights = true, history = false))
        val event = vm.events.first() as SettingsEvent.GuestImported
        assertThat(event.message(context.resources)).isEqualTo("Added to your account: 2 positions, 1 highlight.")
    }

    @Test fun `an AI setting the server did not take is reported and can be tried again`() = runTest {
        val vm = newViewModel()
        for (change in listOf({ vm.toggleAi(true) }, { vm.setStyleTone("casual") }, { vm.setStyleLanguage("it") })) {
            change()
            assertThat(vm.events.first()).isEqualTo(SettingsEvent.AiSaveFailed)
            advanceUntilIdle()
        }
    }

    @Test fun `a pairing code counts down to expired and a new one replaces it`() = runTest {
        store.saveBearerAccount("https://quinio.example", "a@b.c", "tok")
        val codes = ArrayDeque(listOf(PairingCode("https://quinio.example", "first", validForMs = 2_000), null))
        val vm = buildVm(null, requestPairing = { codes.removeFirst() }, elapsedMs = { currentTime })
        runCurrent()

        vm.showPairingCode()
        runCurrent()
        assertThat((vm.pairing.value as PairingState.Ready).secondsLeft).isEqualTo(2)
        advanceTimeBy(1_000)
        runCurrent()
        assertThat((vm.pairing.value as PairingState.Ready).secondsLeft).isEqualTo(1)
        advanceTimeBy(1_000)
        runCurrent()
        assertThat(vm.pairing.value).isEqualTo(PairingState.Expired)

        vm.showPairingCode()
        runCurrent()
        assertThat(vm.pairing.value).isEqualTo(PairingState.Failed)
    }

    @Test fun `closing the pairing dialog stops its countdown`() = runTest {
        store.saveBearerAccount("https://quinio.example", "a@b.c", "tok")
        val vm = buildVm(null, requestPairing = { PairingCode(it.baseUrl, "code", validForMs = 2_000) }, elapsedMs = { currentTime })
        vm.showPairingCode()
        runCurrent()
        vm.hidePairingCode()
        advanceTimeBy(5_000)
        runCurrent()
        assertThat(vm.pairing.value).isEqualTo(PairingState.Hidden)
    }

    @Test fun `insights show the last completed sync of the account in use`() = runTest {
        store.saveBasicAccount("https://one.example", "one", "pw")
        val vm = newViewModel()
        db.syncStateDao().set(SyncStateEntity(insightSyncKey(store.getAccount().highlightScope()), 1234L))
        assertThat(vm.ai.first { it.lastInsightSyncMs != null }.lastInsightSyncMs).isEqualTo(1234L)
        store.saveBasicAccount("https://two.example", "two", "pw")
        vm.ai.first { it.lastInsightSyncMs == null }
        Unit
    }

    @Test fun `a book is saved after the app restarted behind the file picker, and a missing one fails`() = runTest {
        val file = File(booksDir, "book.epub").apply { writeText("the book") }
        val id = db.documentDao().insert(DocumentEntity(metadataId = null, contentHash = "hash", title = "Book", author = null,
            downloadUrl = "", localPath = file.absolutePath, coverPath = null, downloadedAt = 1, catalogId = null))
        val target = android.net.Uri.parse("content://io.theficos.test/document/1")
        val out = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(target, out)
        // A new view model has no list of downloads, as after a restart.
        val vm = buildVm(null, storageBudget = DownloadStorageBudget(db, booksDir, { null }, { emptySet() }))

        vm.exportStorageBook(id, target, context.contentResolver)
        vm.storage.first { it.exported }
        assertThat(out.toString()).isEqualTo("the book")

        vm.exportStorageBook(id + 1, target, context.contentResolver)
        vm.storage.first { it.failed }
        assertThat(vm.storage.value.exported).isFalse()
    }
}
