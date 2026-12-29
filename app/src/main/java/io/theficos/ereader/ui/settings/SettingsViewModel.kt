package io.theficos.ereader.ui.settings

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.auth.CalibreCredentialStore
import io.theficos.ereader.data.ai.AiConfig
import io.theficos.ereader.data.ai.AiHealthResponse
import io.theficos.ereader.data.ai.AiPreferences
import io.theficos.ereader.data.ai.AiRepository
import io.theficos.ereader.data.ai.InsightSyncRepository
import io.theficos.ereader.data.local.db.InsightDao
import io.theficos.ereader.data.local.db.insightSyncKey
import io.theficos.ereader.data.local.db.progressSyncKey
import io.theficos.ereader.di.detailsOwner
import io.theficos.ereader.di.highlightScope
import io.theficos.ereader.ui.stats.StatsClearTarget
import kotlinx.coroutines.flow.collectLatest
import io.theficos.ereader.data.local.db.SyncStateDao
import io.theficos.ereader.data.opds.normalizeCatalogUrl
import io.theficos.ereader.data.sync.SyncEnqueuer
import io.theficos.ereader.data.sync.SyncWork
import io.theficos.ereader.domain.restore.RestoreProgress
import io.theficos.ereader.domain.restore.RestoreSummary
import io.theficos.ereader.reader.ReaderFontFamily
import io.theficos.ereader.reader.ReaderPreferences
import io.theficos.ereader.reader.ReaderPreferencesStore
import io.theficos.ereader.reader.ReaderTheme
import io.theficos.ereader.sideload.EpubExport
import io.theficos.ereader.ui.UiText
import io.theficos.ereader.ui.failureMessage
import io.theficos.ereader.ui.library.LibraryPreferencesStore
import io.theficos.ereader.ui.stats.ReadingStatsRepository
import io.theficos.ereader.ui.onboarding.ConnectServerViewModel
import io.theficos.ereader.ui.onboarding.PairingCode
import io.theficos.ereader.ui.onboarding.requestPairingCode
import io.theficos.ereader.ui.theme.AppTheme
import io.theficos.ereader.ui.theme.AppThemePreferencesStore
import io.theficos.ereader.ui.theme.BackgroundStyle
import io.theficos.ereader.ui.theme.ThemeFamily
import io.theficos.ereader.ui.theme.ThemeMode
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SyncUiState(
    val hasCredentials: Boolean,
    val lastSyncedAtMs: Long?,
    val syncErrorCode: Long? = null,
)

data class AiState(
    val config: AiConfig? = null,
    val preferences: AiPreferences? = null,
    /** An AI switch, tone or language change is on its way to the server. */
    val toggling: Boolean = false,
    val health: AiHealthResponse? = null,
    /** The server did not answer when asked for its AI settings, and none are known. */
    val configFailed: Boolean = false,
    /** Wall-clock millis of the last completed insight sync; null if never synced. */
    val lastInsightSyncMs: Long? = null,
    val syncStatus: InsightSyncStatus = InsightSyncStatus.Idle,
    val selectingProvider: Boolean = false,
    val providerChangeFailed: Boolean = false,
)

/** UI state for the Settings → "Refresh insights" button. */
sealed interface InsightSyncStatus {
    data object Idle : InsightSyncStatus
    data object Syncing : InsightSyncStatus
    data class Error(val message: UiText) : InsightSyncStatus
}

/**
 * One-shot events emitted by [SettingsViewModel] for the UI to render as
 * snackbars. pr-δ: profile-delete success / failure outcomes.
 */
sealed interface SettingsEvent {
    data object ProfileDeleted : SettingsEvent
    data class ProfileDeleteFailed(val message: UiText) : SettingsEvent
    data class RestoreFinished(val summary: RestoreSummary) : SettingsEvent
    data class RestoreFailed(val message: UiText) : SettingsEvent
    data object AiSaveFailed : SettingsEvent
    data class GuestImported(val positions: Int, val highlights: Int, val sessions: Int) : SettingsEvent
}

class SettingsViewModel(
    private val store: CalibreCredentialStore,
    private val readerStore: ReaderPreferencesStore,
    private val syncStateDao: SyncStateDao,
    private val booksDir: File,
    private val aiRepository: AiRepository,
    private val appThemeStore: AppThemePreferencesStore,
    private val insightSyncRepository: InsightSyncRepository? = null,
    private val insightDao: InsightDao? = null,
    private val syncEnqueuer: (Context) -> Unit = { SyncEnqueuer.enqueue(it, expedited = true, replaceExisting = true) },
    private val restoreInProgress: (suspend ((Int, Int) -> Unit) -> RestoreSummary)? = null,
    private val libraryPreferencesStore: LibraryPreferencesStore,
    /** True while found book details are stored, so their switch shows even with AI off. */
    hasStoredDetails: Flow<Boolean> = flowOf(false),
    private val readingStats: ReadingStatsRepository? = null,
    private val storageBudget: DownloadStorageBudget? = null,
    private val restoreDownload: suspend (Long) -> Boolean = { false },
    private val loadGuestPreview: suspend () -> GuestImportPreview? = { null },
    private val importGuestData: suspend (GuestImportPreview, GuestImportChoices) -> Unit = { _, _ -> },
    syncWork: Flow<SyncWork> = flowOf(SyncWork.IDLE),
    private val requestPairing: suspend (AccountCredentials.Bearer) -> PairingCode? = { account ->
        withContext(Dispatchers.IO) { requestPairingCode(ConnectServerViewModel.defaultOnboardingClient(), account) }
    },
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
    val account = store.accountFlow
    private val _storageBudget = MutableStateFlow(StorageBudgetUiState())
    val storage: StateFlow<StorageBudgetUiState> = _storageBudget.asStateFlow()

    fun previewStorage() {
        val budget = storageBudget ?: return
        if (_storageBudget.value.busy) return
        viewModelScope.launch {
            _storageBudget.value = StorageBudgetUiState(busy = true)
            try { _storageBudget.value = StorageBudgetUiState(preview = budget.preview()) }
            catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _storageBudget.value = StorageBudgetUiState(failed = true)
            }
        }
    }
    fun dismissStorage() { if (!_storageBudget.value.busy) _storageBudget.value = StorageBudgetUiState() }
    fun reclaimStorage(ids: Set<Long>) {
        val preview = _storageBudget.value.preview ?: return
        val budget = storageBudget ?: return
        if (_storageBudget.value.busy) return
        viewModelScope.launch {
            _storageBudget.value = StorageBudgetUiState(preview, busy = true)
            try {
                val result = budget.reclaim(preview, ids)
                _storageBudget.value = StorageBudgetUiState(budget.preview(), reclaimed = result)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _storageBudget.value = StorageBudgetUiState(preview, failed = true)
            }
        }
    }
    fun restoreStorageBook(id: Long) {
        val before = _storageBudget.value
        if (before.busy) return
        viewModelScope.launch {
            _storageBudget.value = before.copy(busy = true)
            try {
                check(restoreDownload(id))
                _storageBudget.value = StorageBudgetUiState(storageBudget?.preview())
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _storageBudget.value = before.copy(failed = true)
            }
        }
    }
    fun exportStorageBook(id: Long, uri: android.net.Uri, resolver: android.content.ContentResolver) {
        val before = _storageBudget.value
        if (before.busy) return
        viewModelScope.launch {
            _storageBudget.value = before.copy(busy = true)
            val source = try {
                // The app may have been restarted while the file picker was open, so the list can be gone.
                val preview = before.preview ?: storageBudget?.preview()
                val file = File(checkNotNull(preview?.books?.find { it.id == id }).path)
                withContext(Dispatchers.IO) {
                    check(file.canonicalFile.parentFile == booksDir.canonicalFile)
                    check(!java.nio.file.Files.isSymbolicLink(file.toPath()))
                }
                file
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                null
            }
            val saved = EpubExport.copyTo(resolver, source, uri)
            _storageBudget.value = before.copy(reclaimed = null, failed = !saved, exported = saved)
        }
    }

    private val _guestImport = MutableStateFlow(GuestImportUiState())
    val guestImport: StateFlow<GuestImportUiState> = _guestImport.asStateFlow()

    fun previewGuestImport() {
        if (_guestImport.value.busy) return
        viewModelScope.launch {
            _guestImport.value = GuestImportUiState(busy = true)
            try {
                _guestImport.value = GuestImportUiState(preview = loadGuestPreview())
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _guestImport.value = GuestImportUiState(failed = true)
            }
        }
    }

    fun dismissGuestImport() { if (!_guestImport.value.busy) _guestImport.value = GuestImportUiState() }

    fun importGuest(choices: GuestImportChoices) {
        val preview = _guestImport.value.preview ?: return
        if (_guestImport.value.busy) return
        viewModelScope.launch {
            _guestImport.value = GuestImportUiState(preview, busy = true)
            try {
                importGuestData(preview, choices)
                _guestImport.value = GuestImportUiState()
                _events.trySend(
                    SettingsEvent.GuestImported(
                        positions = if (choices.progress) preview.progressDocumentIds.size else 0,
                        highlights = if (choices.highlights) preview.highlightIds.size else 0,
                        sessions = if (choices.history) preview.sessionIds.size else 0,
                    ),
                )
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _guestImport.value = GuestImportUiState(preview, failed = true)
            }
        }
    }

    /** "Record reading statistics"; null where statistics are not available. */
    val recordReadingStats: StateFlow<Boolean>? = readingStats?.recording

    fun setRecordReadingStats(on: Boolean) = readingStats?.setRecording(on)

    internal val localStatsTarget = readingStats?.let { stats ->
        combine(account, stats.sessionOwner) { credentials, owner ->
            StatsClearTarget(owner, false).takeIf { credentials?.detailsOwner() == owner }
        }
    }
    private val _clearStatsFailed = MutableStateFlow(false)
    internal val clearStatsFailed = _clearStatsFailed.asStateFlow()
    internal fun dismissStatsError() { _clearStatsFailed.value = false }

    internal fun clearReadingStats(target: StatsClearTarget) {
        if (target.synced) return
        viewModelScope.launch {
            _clearStatsFailed.value = readingStats?.clearLocal(target.owner) {
                account.value?.detailsOwner() == target.owner
            } == false
        }
    }

    /** "Tidy up book details": the server may find and tidy details and covers for library books. */
    val tidyDetails: StateFlow<Boolean> = libraryPreferencesStore.flow
        .map { it.tidyDetails }
        .stateIn(viewModelScope, SharingStarted.Eagerly, libraryPreferencesStore.flow.value.tidyDetails)

    val hasStoredDetails: StateFlow<Boolean> = hasStoredDetails.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setTidyDetails(on: Boolean) = libraryPreferencesStore.updateTidyDetails(on)

    private val _pairing = MutableStateFlow<PairingState>(PairingState.Hidden)

    /** The "Add another device" QR code: a short-lived ticket for this Quinio account. */
    val pairing: StateFlow<PairingState> = _pairing.asStateFlow()

    private var pairingJob: Job? = null

    fun showPairingCode() {
        val native = account.value as? AccountCredentials.Bearer ?: return
        pairingJob?.cancel()
        _pairing.value = PairingState.Loading
        pairingJob = viewModelScope.launch {
            // Counted from before the request, so the code never outlives its ticket on screen.
            val asked = elapsedMs()
            val code = requestPairing(native)
            if (code == null) {
                _pairing.value = PairingState.Failed
                return@launch
            }
            while (true) {
                val left = asked + code.validForMs - elapsedMs()
                if (left <= 0) break
                _pairing.value = PairingState.Ready(code, secondsLeft = (left + 999) / 1000)
                delay(left.coerceAtMost(1_000))
            }
            _pairing.value = PairingState.Expired
        }
    }

    fun hidePairingCode() {
        pairingJob?.cancel()
        _pairing.value = PairingState.Hidden
    }

    private val initialAccount = account.value
    val needsReauth = store.needsReauth

    private val _calibre = MutableStateFlow(loadInitialCalibre())

    /** The legacy Calibre-Web sign-in's own form. Empty unless the device is signed in that way. */
    val calibre: StateFlow<CalibreUiState> = _calibre.asStateFlow()

    val readerPreferences: StateFlow<ReaderPreferences> = readerStore.flow
    val appTheme: StateFlow<AppTheme> = appThemeStore.flow
    val backgroundStyle: StateFlow<BackgroundStyle> = appThemeStore.backgroundStyle

    fun setBackgroundStyle(style: BackgroundStyle) { appThemeStore.updateBackgroundStyle(style) }

    private val _sync = MutableStateFlow(
        SyncUiState(
            hasCredentials = initialAccount?.quireSession() != null,
            lastSyncedAtMs = null,
        )
    )
    val sync: StateFlow<SyncUiState> = _sync.asStateFlow()

    /** Whether a sync is waiting for a connection or running now. */
    val syncWork: StateFlow<SyncWork> = syncWork.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncWork.IDLE)

    private val _aiHealth = MutableStateFlow<AiHealthResponse?>(null)
    private val _lastInsightSync = MutableStateFlow<Long?>(null)
    private val _syncStatus = MutableStateFlow<InsightSyncStatus>(InsightSyncStatus.Idle)

    private val _deleteProfileInFlight = MutableStateFlow(false)
    val deleteProfileInFlight: StateFlow<Boolean> = _deleteProfileInFlight.asStateFlow()

    // Buffered, so a result that arrives while another tab is open is shown on return.
    private val _events = Channel<SettingsEvent>(Channel.BUFFERED)
    val events: Flow<SettingsEvent> = _events.receiveAsFlow()

    /**
     * True when a SERVER-BACKED account is configured, gating the restore action.
     *
     * Restore reads the library mirror off quinio-server, so a device with only
     * catalogs can never satisfy it: RestoreInProgressUseCase reaches
     * LibraryClient.resolveBaseUrl() on its first statement and throws because
     * quireServerUrlOrNull() is null. Offering the action anyway put an internal
     * exception string in front of a user who had done nothing wrong.
     */
    val isConnected: StateFlow<Boolean> =
        store.accountFlow
            .map { it != null }
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                store.accountFlow.value != null,
            )

    private val _restoreRunning = MutableStateFlow(false)
    val restoreRunning: StateFlow<Boolean> = _restoreRunning.asStateFlow()

    private val _restoreProgress = MutableStateFlow<RestoreProgress?>(null)
    val restoreProgress: StateFlow<RestoreProgress?> = _restoreProgress.asStateFlow()

    private val _selectingProvider = MutableStateFlow(false)
    private val _providerChangeFailed = MutableStateFlow(false)
    private val _savingAi = MutableStateFlow(false)

    val ai: StateFlow<AiState> = combine(
        combine(aiRepository.config, aiRepository.configFailed, aiRepository.preferences, _aiHealth) { c, failed, p, h ->
            AiState(config = c, configFailed = failed, preferences = p, health = h)
        },
        _lastInsightSync,
        _syncStatus,
        _savingAi,
        combine(_selectingProvider, _providerChangeFailed, ::Pair),
    ) { state, lastSync, syncStatus, saving, (selecting, failed) ->
        state.copy(
            toggling = saving,
            lastInsightSyncMs = lastSync,
            syncStatus = syncStatus,
            selectingProvider = selecting,
            providerChangeFailed = failed,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        AiState(),
    )

    init {
        viewModelScope.launch {
            account.collectLatest { current ->
                val enabled = current?.quireSession() != null
                _sync.value = SyncUiState(enabled, null)
                if (enabled) {
                    val key = progressSyncKey(current.highlightScope())
                    combine(syncStateDao.observeLastPulled(key), syncStateDao.observeLastPulled("$key:error")) { at, error ->
                        SyncUiState(true, at, error)
                    }.collect { state -> if (account.value == current) _sync.value = state }
                }
            }
        }
        viewModelScope.launch {
            account.collectLatest { current ->
                syncStateDao.observeLastPulled(insightSyncKey(current.highlightScope())).collect { at ->
                    // Before the first recorded sync, the newest stored insight is the best guess.
                    _lastInsightSync.value = at ?: insightDao?.latestSyncedAt()
                }
            }
        }
        viewModelScope.launch {
            var previous = initialAccount
            account.collect { current ->
                if (current == previous) return@collect
                _guestImport.value = GuestImportUiState()
                _storageBudget.value = StorageBudgetUiState()
                val previousSession = previous?.quireSession()
                previous = current
                _calibre.value = loadInitialCalibre(current)
                val session = current?.quireSession()
                if (session != previousSession) {
                    _aiHealth.value = null
                    if (session != null) refreshAi()
                }
            }
        }
        viewModelScope.launch {
            aiRepository.refresh()
            _aiHealth.value = aiRepository.fetchHealth()
        }
    }

    private fun AccountCredentials.quireSession(): AccountCredentials? = when (this) {
        is AccountCredentials.Bearer -> copy(previousHighlightScopes = emptyList())
        is AccountCredentials.Basic -> this
        is AccountCredentials.OpdsOnly -> null
    }

    /** Ask the server again for its AI settings and their health. */
    fun refreshAi() {
        viewModelScope.launch {
            val session = account.value?.quireSession()
            aiRepository.refresh()
            val health = aiRepository.fetchHealth()
            if (session == account.value?.quireSession()) _aiHealth.value = health
        }
    }

    private fun loadInitialCalibre(current: AccountCredentials? = account.value): CalibreUiState {
        val legacy = current as? AccountCredentials.Basic
        return CalibreUiState(
            baseUrl = legacy?.baseUrl.orEmpty(),
            username = legacy?.username.orEmpty(),
            password = legacy?.password.orEmpty(),
            quireServerUrl = legacy?.quireServerUrl.orEmpty(),
            saved = legacy != null,
        )
    }

    fun onBaseUrlChange(value: String) { _calibre.value = _calibre.value.copy(baseUrl = value, saved = false, error = null) }
    fun onUsernameChange(value: String) { _calibre.value = _calibre.value.copy(username = value, saved = false) }
    fun onPasswordChange(value: String) { _calibre.value = _calibre.value.copy(password = value, saved = false) }
    fun onQuireServerUrlChange(value: String) {
        _calibre.value = _calibre.value.copy(quireServerUrl = value, saved = false, error = null)
    }

    /** Save the legacy sign-in's form. Calibre-Web is no longer a sign-in for anyone else. */
    fun saveCalibre() {
        val form = _calibre.value
        if (account.value !is AccountCredentials.Basic) return
        if (form.username.isBlank() || form.password.isBlank()) return
        val baseUrl = normalizeCatalogUrl(form.baseUrl)?.takeUnless { '?' in it }?.trimEnd('/')
        val quireUrl = normalizeCatalogUrl(form.quireServerUrl)?.takeUnless { '?' in it }?.trimEnd('/')
        if (baseUrl == null || (form.quireServerUrl.isNotBlank() && quireUrl == null)) {
            _calibre.value = form.copy(error = uiText(R.string.onboarding_invalid_quire_url))
            return
        }
        store.saveBasicAccount(baseUrl, form.username, form.password, quireUrl)
        _calibre.value = loadInitialCalibre()
    }

    /**
     * Sign out of the Quinio account or the legacy sign-in. With [keepCatalogs] the catalogs stay on
     * this device for reading; without it the device forgets them. The Quinio account keeps its copy.
     */
    fun signOut(keepCatalogs: Boolean) {
        store.signOut(keepCatalogs)
    }

    fun setAppThemeFamily(family: ThemeFamily) {
        appThemeStore.update(appTheme.value.copy(family = family))
    }

    fun setAppThemeMode(mode: ThemeMode) {
        appThemeStore.update(appTheme.value.copy(mode = mode))
    }
    fun setFontScale(value: Double) { readerStore.update { it.copy(fontScale = value.coerceIn(0.5, 2.0)) } }
    fun setTheme(theme: ReaderTheme) { readerStore.update { it.copy(theme = theme) } }
    fun setFontFamily(family: ReaderFontFamily) { readerStore.update { it.copy(fontFamily = family) } }
    fun setLineSpacing(value: Double) { readerStore.update { it.copy(lineSpacing = value.coerceIn(1.0, 1.8)) } }

    fun syncNow(context: Context) {
        if (!_sync.value.hasCredentials) return
        syncEnqueuer(context)
    }

    fun resetSync(context: Context) {
        viewModelScope.launch {
            syncStateDao.clearAll()
            _sync.value = _sync.value.copy(lastSyncedAtMs = null)
            syncEnqueuer(context)
        }
    }

    fun setAiProvider(providerId: String) {
        if (_selectingProvider.value) return
        _selectingProvider.value = true
        _providerChangeFailed.value = false
        viewModelScope.launch {
            try {
                aiRepository.setProvider(providerId)
                _aiHealth.value = aiRepository.fetchHealth()
            } catch (_: Exception) {
                _providerChangeFailed.value = true
            } finally {
                _selectingProvider.value = false
            }
        }
    }

    fun toggleAi(enabled: Boolean) = saveAi { aiRepository.setEnabled(enabled) }

    fun setStyleTone(tone: String) = saveAi { aiRepository.setStyleTone(tone) }

    fun setStyleLanguage(language: String) = saveAi { aiRepository.setStyleLanguage(language) }

    private fun saveAi(change: suspend () -> Unit) {
        if (_savingAi.value) return
        _savingAi.value = true
        viewModelScope.launch {
            try {
                change()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("SettingsViewModel", "saving an AI setting failed", error)
                _events.trySend(SettingsEvent.AiSaveFailed)
            } finally {
                _savingAi.value = false
            }
        }
    }

    /**
     * pr-δ: delete the server-side reader profile. Idempotent — DELETE
     * `/ai/v1/profile` returns 204 whether or not a row existed. Re-entrancy
     * is guarded so a button mash can't fire two in-flight requests.
     */
    fun deleteReaderProfile() {
        if (_deleteProfileInFlight.value) return
        _deleteProfileInFlight.value = true
        viewModelScope.launch {
            try {
                aiRepository.deleteProfile()
                _events.trySend(SettingsEvent.ProfileDeleted)
            } catch (t: Throwable) {
                _events.trySend(SettingsEvent.ProfileDeleteFailed(failureMessage(t)))
            } finally {
                _deleteProfileInFlight.value = false
            }
        }
    }

    /**
     * PR-η: user-initiated "Refresh insights" trigger from the AI section. Runs
     * the sync in-band (no debounce) so the spinner is visible. Updates the
     * displayed "last synced" timestamp on success.
     */
    fun refreshInsights() {
        val repo = insightSyncRepository ?: return
        viewModelScope.launch {
            _syncStatus.value = InsightSyncStatus.Syncing
            val result = repo.syncNow()
            _syncStatus.value = when (result) {
                is InsightSyncRepository.SyncResult.Synced,
                is InsightSyncRepository.SyncResult.Skipped -> InsightSyncStatus.Idle
                is InsightSyncRepository.SyncResult.Failed ->
                    InsightSyncStatus.Error(failureMessage(result.error))
            }
        }
    }

    /**
     * Task 5: user-initiated "Restore in-progress books" trigger from the
     * Storage & sync section. Runs [RestoreInProgressUseCase] and emits a
     * one-shot [SettingsEvent.RestoreFinished] (or [SettingsEvent.RestoreFailed])
     * for the UI to render as a snackbar. Re-entrancy is guarded so a button
     * mash can't fire two concurrent restores.
     */
    fun restoreInProgressBooks() {
        val restore = restoreInProgress ?: return
        if (_restoreRunning.value) return
        _restoreRunning.value = true
        viewModelScope.launch {
            try {
                _events.trySend(
                    SettingsEvent.RestoreFinished(
                        restore { done, total -> _restoreProgress.value = RestoreProgress(done, total) },
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                _events.trySend(SettingsEvent.RestoreFailed(failureMessage(t)))
            } finally {
                _restoreRunning.value = false
                _restoreProgress.value = null
            }
        }
    }
}

sealed interface PairingState {
    data object Hidden : PairingState
    data object Loading : PairingState
    data object Failed : PairingState
    data object Expired : PairingState
    data class Ready(val code: PairingCode, val secondsLeft: Long) : PairingState
}

data class CalibreUiState(
    val baseUrl: String,
    val username: String,
    val password: String,
    val quireServerUrl: String,
    val saved: Boolean,
    val error: UiText? = null,
)
