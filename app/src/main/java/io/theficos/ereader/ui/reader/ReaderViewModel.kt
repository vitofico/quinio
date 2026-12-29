package io.theficos.ereader.ui.reader

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.Progress
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.HighlightRepository
import io.theficos.ereader.data.local.ProgressRepository
import io.theficos.ereader.reader.EpubAsset
import io.theficos.ereader.reader.HighlightLocation
import io.theficos.ereader.reader.HighlightNavigator
import io.theficos.ereader.reader.PAGE_START_ANCHOR_JS
import io.theficos.ereader.reader.ProgressTracker
import io.theficos.ereader.reader.ReaderPreferences
import io.theficos.ereader.reader.ReaderPreferencesStore
import io.theficos.ereader.reader.ReadiumFactory
import io.theficos.ereader.reader.countWords
import io.theficos.ereader.reader.evaluateReaderJavascript
import io.theficos.ereader.reader.locatorAtPercent
import io.theficos.ereader.reader.parsePageStartAnchor
import io.theficos.ereader.reader.resizeAnchor
import io.theficos.ereader.ui.UiText
import io.theficos.ereader.ui.stats.ReadingStatsSink
import io.theficos.ereader.ui.stats.StatsBook
import io.theficos.ereader.ui.stats.statsKey
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.positions

class ReaderViewModel(
    private val documentId: Long,
    private val docs: DocumentRepository,
    progress: ProgressRepository,
    private val readium: ReadiumFactory,
    private val preferencesStore: ReaderPreferencesStore,
    highlightRepository: HighlightRepository,
    // How the reader asks Readium whereabouts in the DOM the current page starts. A seam so
    // the re-anchor can be tested without a live WebView; see ReaderViewportResizeTest.
    private val readDomAnchor: suspend (EpubNavigatorFragment?) -> Locator? =
        ::readPageStartAnchor,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val bookmarks: io.theficos.ereader.data.local.db.MemoryBookmarkDao? = null,
    private val accountKey: () -> String = { "device-local" },
    private val accountChanges: kotlinx.coroutines.flow.Flow<String>? = null,
    private val restoreNavigator: suspend (EpubNavigatorFragment?, Locator) -> Boolean = { nav, anchor ->
        nav?.go(anchor, false) ?: false
    },
    private val navigateExplicit: suspend (EpubNavigatorFragment?, Locator) -> Boolean = { nav, target -> nav?.go(target, false) ?: false },
    private val verifyAnchor: suspend (EpubNavigatorFragment?, Locator, ReaderPreferences) -> Boolean = ::verifyReaderAnchor,
    private val openPublication: suspend (Document) -> Publication = { doc ->
        readium.open(EpubAsset(doc.id, File(doc.localPath), doc.title))
    },
    stats: ReadingStatsSink? = null,
    private val countWords: suspend (Publication) -> Long? = { it.countWords() },
    /** A clock that only moves forward, for how long a session lasts. */
    elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val initialOwner: String = accountKey(),
    private val writeScope: kotlinx.coroutines.CoroutineScope? = null,
    private val enqueueAfterCommit: () -> Unit = {},
    private val onReadingStarted: (String) -> Unit = {},
    private val pauseClient: io.theficos.ereader.data.library.PauseClient? = null,
) : ViewModel() {

    private val readerOwner = initialOwner
    private val positionGate = ReadingPositionGate()
    private val progress = progress.forCurrentOwner()
    private val stats = stats?.forCurrentOwner()

    // Reading statistics. Nothing the reader composes reads from here, and nothing is written
    // until a session ends, so recording adds no work to a page turn and no recomposition.
    private var statsBook: StatsBook? = null
    private var inForeground = false
    private val session = ReadingSessionRecorder(elapsed = elapsedMs, wallNow = nowMs, emit = { recorded ->
        statsBook?.let { book -> stats?.record(book, recorded) }
    })

    init {
        viewModelScope.launch {
            stats?.recordingEnabled?.collect { enabled ->
                if (!enabled) session.end() else if (inForeground && statsBook != null) session.begin()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                delay(60_000L)
                withContext(Dispatchers.Main) { checkpointReadingSession() }
            }
        }
    }

    internal fun checkpointReadingSession() {
        if (inForeground) statsBook?.let { book -> session.snapshot()?.let { stats?.checkpoint(book, it) } }
    }

    /** The reader is on screen and the app in front (lifecycle start). */
    fun onReaderStarted() {
        inForeground = true
        if (statsBook != null) session.begin()
    }

    /** The app went to the background, the screen turned off, or the reader is leaving. */
    fun onReaderPaused() = tracker.flushForSync()

    fun onReaderStopped() {
        inForeground = false
        session.end()
    }

    internal val highlighting = ReaderHighlights(highlightRepository, viewModelScope)
    private val _highlightsVisible = MutableStateFlow(false)
    internal val highlightsVisible = _highlightsVisible.asStateFlow()
    private val _jumpingHighlight = MutableStateFlow<String?>(null)
    internal val jumpingHighlight = _jumpingHighlight.asStateFlow()
    private val _highlightJumpError = MutableStateFlow<UiText?>(null)
    internal val highlightJumpError = _highlightJumpError.asStateFlow()
    private val _highlightPositionUncertain = MutableStateFlow(false)
    internal val highlightPositionUncertain = _highlightPositionUncertain.asStateFlow()
    private var highlightNavigator: HighlightNavigator? = null
    private var highlightJumpJob: Job? = null
    private var explicitNavigationJob: Job? = null
    private var highlightJumpGeneration = 0L
    private var closingHighlights = false
    private var highlightProgressBlocked: Boolean
        get() = positionGate.held(ReadingPositionGate.Hold.HIGHLIGHT)
        set(value) { positionGate.set(ReadingPositionGate.Hold.HIGHLIGHT, value) }

    init {
        viewModelScope.launch {
            highlighting.items.collect { items ->
                attemptNotebookHighlight()
                _jumpingHighlight.value?.let { id ->
                    if (items.none { it.id == id }) cancelHighlightJump()
                }
            }
        }
    }

    internal fun openHighlights() {
        _chromeAutoHides.value = false
        _chromeVisible.value = true
        _highlightJumpError.value = null
        _highlightsVisible.value = true
        closingHighlights = false
    }

    internal fun closeHighlights() {
        if (_highlightPositionUncertain.value) return
        if (_jumpingHighlight.value != null) {
            closingHighlights = true
            cancelHighlightJump()
        } else _highlightsVisible.value = false
    }

    internal fun bindHighlightNavigator(next: HighlightNavigator?) {
        if (highlightNavigator !== next) {
            cancelHighlightJump()
            highlightProgressBlocked = false
            _highlightPositionUncertain.value = false
        }
        highlightNavigator = next
        attemptNotebookHighlight()
    }

    private var pendingNotebookHighlight: String? = null
    fun queueNotebookHighlight(id: String) {
        pendingNotebookHighlight = id
        attemptNotebookHighlight()
    }
    private fun attemptNotebookHighlight() {
        val id = pendingNotebookHighlight ?: return
        if (highlightNavigator == null || highlighting.loading.value || highlighting.items.value.none { it.id == id }) return
        pendingNotebookHighlight = null
        openHighlights()
        jumpToHighlight(id)
    }

    private fun cancelHighlightJump() {
        highlightJumpGeneration++
        highlightJumpJob?.cancel()
    }

    internal fun jumpToHighlight(id: String) {
        if (_jumpingHighlight.value != null || _highlightPositionUncertain.value) return
        val item = highlighting.items.value.firstOrNull { it.id == id } ?: return
        val target = HighlightLocation.parse(item.locator)?.locator ?: return
        val driver = highlightNavigator ?: return
        val nav = navigator
        explicitNavigationJob?.cancel()
        _seekOrigin.value = null
        val generation = ++highlightJumpGeneration
        _jumpingHighlight.value = id
        _highlightJumpError.value = null
        highlightProgressBlocked = true
        clearPendingResize()
        session.onJump()
        highlightJumpJob = viewModelScope.launch {
            try {
                val success = driver.jump(target) {
                    generation == highlightJumpGeneration && highlightNavigator === driver &&
                        highlighting.items.value.any { it.id == id && it.locator == item.locator }
                }
                if (generation == highlightJumpGeneration) {
                    if (success) _highlightsVisible.value = false
                    else _highlightJumpError.value = uiText(R.string.reader_highlight_jump_failed)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == highlightJumpGeneration)
                    _highlightJumpError.value = uiText(R.string.reader_highlight_jump_failed)
            } finally {
                if (highlightNavigator === driver && navigator === nav) {
                    if (driver.safeToPublish) {
                        highlightProgressBlocked = false
                        // Cancellation before staging can race the pre-configuration callback.
                        // A safe unchanged transaction does not mean that resize has settled.
                        if (pendingRotationAnchor == null) {
                            invalidateDomAnchor()
                            session.onJump()
                            driver.currentLocator?.let { publishLocator(it, jump = true) }
                        }
                        _highlightPositionUncertain.value = false
                        if (closingHighlights) _highlightsVisible.value = false
                    } else if (driver.isAlive) {
                        _highlightPositionUncertain.value = true
                        _highlightJumpError.value = uiText(R.string.reader_highlight_return_failed)
                        _highlightsVisible.value = true
                    }
                }
                _jumpingHighlight.value = null
                closingHighlights = false
                if (highlightNavigator === driver && driver.safeToPublish && pendingRotationAnchor != null)
                    reanchorViewport()
            }
        }
    }

    internal val bookSearch = ReaderBookSearch(viewModelScope)
    private val exploration = ReadingExploration(positionGate)
    private val _exploring = MutableStateFlow(false)
    val exploring = _exploring.asStateFlow()
    private val _navigationBusy = MutableStateFlow(false)
    val navigationBusy = _navigationBusy.asStateFlow()
    private val _navigationError = MutableStateFlow(false)
    val navigationError = _navigationError.asStateFlow()
    private var explorationJob: Job? = null

    internal fun chapters() = (_state.value as? ReaderUiState.Open)?.let { readerChapters(it.publication) }.orEmpty()
    fun searchBook(query: String, offset: Int = 0) { (_state.value as? ReaderUiState.Open)?.let { bookSearch.search(it.publication, query, offset) } }

    internal suspend fun pastMentions(query: String, offset: Int): List<Locator> {
        val nav = navigator ?: return emptyList()
        val book = _state.value as? ReaderUiState.Open ?: return emptyList()
        val current = nav.currentLocator.value
        val owner = loadedAccount ?: return emptyList()
        fun currentReader() = navigator === nav && current == nav.currentLocator.value &&
            current == _currentLocator.value && loadedAccount == owner && accountKey() == owner &&
            !_exploring.value && !suppressLocatorPublishing && !highlightProgressBlocked
        if (!currentReader()) return emptyList()
        val anchor = try {
            readDomAnchor(nav)?.takeIf { it.href == current.href && verifyAnchor(nav, it, preferences.value) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        if (!currentReader()) return emptyList()
        val order = book.publication.readingOrder.map { book.publication.locatorFromLink(it) ?: return emptyList() }
        val found = withContext(Dispatchers.IO) {
            readPastMentions(book.document.localPath, order, current, anchor?.text?.highlight, query, offset)
        }
        return if (currentReader()) found else emptyList()
    }

    internal suspend fun currentReference(): String? {
        val nav = navigator ?: return null
        val open = _state.value as? ReaderUiState.Open ?: return null
        val hash = open.document.identity.contentHash?.take(12)?.lowercase() ?: return null
        val current = nav.currentLocator.value
        val resource = current.href.toString().substringBefore('#')
        val index = open.publication.readingOrder.indexOfFirst { it.href.toString().substringBefore('#') == resource }
        if (index < 0 || !hash.matches(Regex("[a-f0-9]{12}"))) return null
        val number = try { evaluateReaderJavascript(nav, referenceScript(), resource)?.value?.toIntOrNull() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: return null
        if (nav !== navigator || nav.currentLocator.value != current || loadedAccount != accountKey()) return null
        return ReaderReference(hash, index + 1, number).toString()
    }

    internal fun exploreReference(reference: ReaderReference): Boolean {
        val open = _state.value as? ReaderUiState.Open ?: return false
        if (reference.edition != open.document.identity.contentHash?.take(12)?.lowercase()) return false
        val link = open.publication.readingOrder.getOrNull(reference.chapter - 1) ?: return false
        val target = open.publication.locatorFromLink(link) ?: return false
        return explore(target, reference.block)
    }

    fun explore(locator: Locator): Boolean = explore(locator, null)

    private fun explore(locator: Locator, referenceBlock: Int?): Boolean {
        if (_navigationBusy.value || suppressLocatorPublishing || highlightProgressBlocked || loadedAccount != accountKey() || navigator == null) return false
        val live = recreationLocator() ?: return false
        beginExploration(live)
        navigateExploration(locator, returning = false, referenceBlock = referenceBlock)
        return true
    }

    private fun beginExploration(at: Locator) {
        exploration.begin(at)
        _exploring.value = true
        _seekOrigin.value = null
    }

    /**
     * A tapped link inside the book, a note number for one, is a look elsewhere like a contents
     * entry. True leaves the link to Readium: its target then becomes reading progress only once
     * the reader reads on from there.
     */
    internal fun followsLink(link: Link): Boolean {
        val target = (_state.value as? ReaderUiState.Open)?.publication?.locatorFromLink(link)
        if (target != null && explore(target)) return false
        readingGesture = false
        return true
    }

    fun returnFromExploration() { exploration.origin?.let { navigateExploration(it, returning = true) } }

    fun keepExploration() {
        if (_navigationBusy.value || _navigationError.value || suppressLocatorPublishing || highlightProgressBlocked) return
        exploration.finish()
        _exploring.value = false
        readingGesture = false
        _currentLocator.value?.let { publishLocator(it, jump = true) }
    }

    private fun navigateExploration(target: Locator, returning: Boolean, referenceBlock: Int? = null) {
        if (_navigationBusy.value) return
        val nav = navigator ?: return
        val owner = loadedAccount
        _navigationBusy.value = true
        _navigationError.value = false
        explorationJob = viewModelScope.launch {
            try {
                session.onJump()
                // Readium owns standard TOC and search locators; structural highlight anchors
                // use their separate verified transaction and must not be reinterpreted here.
                val accepted = (referenceBlock != null && nav.currentLocator.value.href == target.href) || navigateExplicit(nav, target)
                val success = accepted && withTimeoutOrNull(5_000L) {
                    var destination = target
                    if (referenceBlock != null) {
                        while (true) {
                            if (nav !== navigator || accountKey() != owner) return@withTimeoutOrNull false
                            val result = evaluateReaderJavascript(nav, referenceScript(referenceBlock), target.href.toString())
                            if (result != null) {
                                destination = parsePageStartAnchor(result.value, target.href, target.mediaType)
                                    ?: return@withTimeoutOrNull false
                                if (!navigateExplicit(nav, destination)) return@withTimeoutOrNull false
                                break
                            }
                            delay(100)
                        }
                    }
                    while (true) {
                        val confirmed = if (referenceBlock == null && !returning && !target.text.highlight.isNullOrBlank()) verifySearchTarget(nav, target)
                            else verifyAnchor(nav, destination, preferences.value)
                        if (confirmed) break
                        delay(100)
                    }
                    true
                } == true
                if (success && owner == accountKey() && nav === navigator) {
                    invalidateDomAnchor()
                    if (returning) { exploration.finish(); _exploring.value = false }
                } else _navigationError.value = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { _navigationError.value = true }
            finally { _navigationBusy.value = false }
        }
    }

    private val _stoppingMinutes = MutableStateFlow<IntRange?>(null)
    val stoppingMinutes = _stoppingMinutes.asStateFlow()
    private var stoppingEstimateJob: Job? = null
    fun estimateStoppingTime(point: StoppingPoint?) {
        stoppingEstimateJob?.cancel()
        _stoppingMinutes.value = null
        val fraction = point?.fractionOfBook ?: return
        val book = statsBook ?: return
        stoppingEstimateJob = viewModelScope.launch {
            val range = stats?.stoppingRange(book.key, fraction) ?: return@launch
            // A previous pace cannot predict an illustration. Check the displayed resource locally.
            if (readPageString("document.body.innerText")?.any(Char::isLetterOrDigit) == true) _stoppingMinutes.value = range
        }
    }

    internal suspend fun chapterSpeech(): ChapterSpeech? {
        val publication = (_state.value as? ReaderUiState.Open)?.publication ?: return null
        val text = readPageString("document.body.innerText") ?: return null
        val page = try { readDomAnchor(navigator) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        return ChapterSpeech(text, publication.metadata.languages.firstOrNull(),
            startAt = page?.text?.highlight, progression = navigator?.currentLocator?.value?.locations?.progression)
    }

    internal suspend fun reachedFragment(ids: List<String>): String? = readPageString(reachedFragmentScript(ids))

    private suspend fun readPageString(script: String): String? {
        val nav = navigator ?: return null
        val raw = try { evaluateReaderJavascript(nav, script, nav.currentLocator.value.href.toString())?.value }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: return null
        return runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull()
    }

    fun canMoveSpeechSection(offset: Int): Boolean {
        val publication = (_state.value as? ReaderUiState.Open)?.publication ?: return false
        val current = navigator?.currentLocator?.value?.href?.toString()?.substringBefore('#') ?: return false
        val index = publication.readingOrder.indexOfFirst { it.href.toString().substringBefore('#') == current }
        return index >= 0 && index + offset in publication.readingOrder.indices
    }

    suspend fun moveSpeechSection(offset: Int): Boolean {
        if (suppressLocatorPublishing || highlightProgressBlocked || _navigationBusy.value || loadedAccount != accountKey()) return false
        val owner = loadedAccount ?: return false
        val nav = navigator ?: return false
        val publication = (_state.value as? ReaderUiState.Open)?.publication ?: return false
        val current = nav.currentLocator.value.href.toString().substringBefore('#')
        val index = publication.readingOrder.indexOfFirst { it.href.toString().substringBefore('#') == current }
        if (index < 0) return false
        val link = publication.readingOrder.getOrNull(index + offset) ?: return false
        val target = publication.locatorFromLink(link) ?: return false
        val origin = recreationLocator() ?: return false
        beginExploration(origin)
        _navigationBusy.value = true
        _navigationError.value = false
        try {
            session.onJump()
            if (!navigateExplicit(nav, target)) { _navigationError.value = true; return false }
            val confirmed = withTimeoutOrNull(5_000L) {
                while (!verifyAnchor(nav, target, preferences.value)) {
                    if (loadedAccount != owner || accountKey() != owner || navigator !== nav) return@withTimeoutOrNull false
                    delay(100)
                }
                loadedAccount == owner && accountKey() == owner && navigator === nav
            } == true
            _navigationError.value = !confirmed
            return confirmed
        } catch (cancelled: CancellationException) {
            // Dismissing speech cancels the sheet's coroutine. The navigator can already have
            // moved, so keep Return available but block Keep here for an unverified jump.
            if (loadedAccount == owner && _exploring.value) _navigationError.value = true
            throw cancelled
        } catch (_: Exception) { _navigationError.value = true; return false }
        finally { _navigationBusy.value = false }
    }

    suspend fun exploreSpokenSentence(text: String): Boolean {
        val publication = (_state.value as? ReaderUiState.Open)?.publication ?: return false
        val current = navigator?.currentLocator?.value?.href ?: return false
        val owner = loadedAccount ?: return false
        val nav = navigator
        val matches = try {
            withContext(Dispatchers.Default) { findBookMatches(publication, text, chapter = current.toString().substringBefore('#')) }
        }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return false }
        if (loadedAccount != owner || accountKey() != owner || navigator !== nav || navigator?.currentLocator?.value?.href != current) return false
        val target = matches.singleOrNull() ?: return false
        return explore(target)
    }

    fun startHighlightMode() {
        _chromeAutoHides.value = false
        _chromeVisible.value = true
        highlighting.enterMode()
        highlighting.notify(uiText(R.string.reader_highlight_mode_hint))
    }

    fun finishHighlightMode() = highlighting.leaveMode()

    private val _state = MutableStateFlow<ReaderUiState>(ReaderUiState.Loading)
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    private val _locatorUpdates = MutableSharedFlow<Locator>(extraBufferCapacity = 64)
    val locatorUpdates: SharedFlow<Locator> = _locatorUpdates.asSharedFlow()

    private val _currentLocator = MutableStateFlow<Locator?>(null)
    val currentLocator: StateFlow<Locator?> = _currentLocator.asStateFlow()

    private val _positions = MutableStateFlow<List<Locator>?>(null)
    val positions: StateFlow<List<Locator>?> = _positions.asStateFlow()

    private var positionsJob: Job? = null

    private val editionKey = MutableStateFlow<String?>(null)
    private val typography = preferencesStore.editionTypography
    val preferences: StateFlow<ReaderPreferences> = kotlinx.coroutines.flow.combine(
        preferencesStore.flow, editionKey, typography.revision,
    ) { defaults, key, _ -> typography.effective(key, defaults) }
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, preferencesStore.flow.value)
    val editionTypographyEnabled: StateFlow<Boolean> = kotlinx.coroutines.flow.combine(editionKey, typography.revision) { key, _ ->
        key != null && typography.enabled(key)
    }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)

    private var pendingEditionReset = false

    fun setEditionTypography(enabled: Boolean) {
        val key = editionKey.value ?: return
        if (enabled) typography.enable(key) else {
            // Go through the same anchor capture as any layout-affecting preference change.
            updatePreferences(preferencesStore.flow.value, resetEdition = true)
        }
    }

    private fun storePreferences(next: ReaderPreferences) {
        if (pendingEditionReset) {
            editionKey.value?.let(typography::reset)
            pendingEditionReset = false
            return
        }
        val key = editionKey.value
        if (key != null && typography.enabled(key)) {
            typography.update(key, preferences.value, next)
            preferencesStore.update { it.copy(theme = next.theme, tapNavigationEnabled = next.tapNavigationEnabled, keepScreenAwake = next.keepScreenAwake, immersiveReading = next.immersiveReading) }
        } else preferencesStore.update { next }
    }

    private val _chromeVisible = MutableStateFlow(true)
    val chromeVisible: StateFlow<Boolean> = _chromeVisible.asStateFlow()

    fun setChromeVisible(visible: Boolean) {
        _chromeVisible.value = visible
    }

    /**
     * True until the reader first shows or hides the controls. Only the reveal on opening a book
     * hides itself on a timer: controls the reader asked for stay until their next tap, so a slow
     * reach for the slider cannot land on the page after the bars have gone and turn it instead.
     */
    private val _chromeAutoHides = MutableStateFlow(true)
    val chromeAutoHides: StateFlow<Boolean> = _chromeAutoHides.asStateFlow()

    /** Opening a menu in the bar uses the controls as much as a tap does, so they stay under it. */
    fun keepChrome() {
        _chromeAutoHides.value = false
    }

    fun toggleChrome() {
        _chromeAutoHides.value = false
        _chromeVisible.value = !_chromeVisible.value
    }

    fun updatePreferences(next: ReaderPreferences, resetEdition: Boolean = false) {
        pendingEditionReset = resetEdition
        val previous = preferences.value
        val layoutChanged = previous.copy(theme = next.theme, tapNavigationEnabled = next.tapNavigationEnabled, keepScreenAwake = next.keepScreenAwake) != next
        if (!layoutChanged) {
            // A draft reverted before capture finishes has no layout work left to commit.
            if (pendingPreferenceTarget.value != null) clearPendingResize()
            storePreferences(next)
            return
        }
        pendingPreferenceTarget.value = next
        if (preferenceCaptureJob?.isActive == true) return
        if (pendingRotationAnchor != null) {
            preferenceReflowPending = true
            pendingPreferenceTarget.value = null
            storePreferences(next)
            return
        }
        val live = _currentLocator.value
        beginViewportResize()
        preferenceReflowPending = pendingRotationAnchor != null
        if (live == null || pendingRotationAnchor == null) {
            pendingPreferenceTarget.value = null
            storePreferences(next)
            return
        }
        val generation = anchorGeneration
        // A deliberate preference change can await the current DOM before changing it. Keep
        // the original point across a slider gesture, coalescing events while JS is in flight.
        preferenceCaptureJob = viewModelScope.launch {
            val fresh = try {
                withTimeoutOrNull(ANCHOR_OBSERVATION_TIMEOUT_MS) { readDomAnchor(navigator) }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) { null }
            if (generation != anchorGeneration || pendingRotationAnchor == null) return@launch
            if (fresh == null) {
                pendingEditionReset = false
                pendingPreferenceTarget.value = null
                _anchorRecovery.value = true
                return@launch
            }
            pendingRotationAnchor = resizeAnchor(live, fresh.takeIf { !it.text.highlight.isNullOrBlank() } ?: domAnchor)
            if (fresh?.href == live.href && !fresh.text.highlight.isNullOrBlank()) domAnchor = fresh
            val target = pendingPreferenceTarget.value ?: return@launch
            pendingPreferenceTarget.value = null
            storePreferences(target)
        }
    }

    /** Preference re-pagination changes the page grid without changing the Compose viewport. */
    fun onPreferencesApplied() {
        if (!preferenceReflowPending) return
        schedulePreferenceReanchor()
    }

    private fun schedulePreferenceReanchor() {
        preferenceReflowJob?.cancel()
        preferenceReflowJob = viewModelScope.launch {
            delay(600)
            completeViewportResize()
        }
    }

    fun recreationLocator(): Locator? = _currentLocator.value?.let { resizeAnchor(it, domAnchor) }


    private val _memoryScope = MutableStateFlow(readerOwner)
    val memoryScope = _memoryScope.asStateFlow()
    private val _memory = MutableStateFlow<io.theficos.ereader.data.local.db.MemoryBookmark?>(null)
    val memory = _memory.asStateFlow()
    private val _memoryReady = MutableStateFlow(false)
    val memoryReady = _memoryReady.asStateFlow()
    private val _memoryBusy = MutableStateFlow(false)
    val memoryBusy = _memoryBusy.asStateFlow()
    private val _memoryError = MutableStateFlow(false)
    val memoryError = _memoryError.asStateFlow()
    private var memoryJob: Job? = null
    private var loadedAccount: String? = null

    init {
        viewModelScope.launch {
            accountChanges?.collect { owner ->
                _memoryScope.value = owner
                if (loadedAccount != null && loadedAccount != owner) {
                    session.end()
                    inForeground = false
                    _state.value = accountChanged
                    loadedAccount = null
                    explorationJob?.cancel()
                    bookSearch.cancel()
                    exploration.finish()
                    _seekOrigin.value = null
                    pauseSharing = null
                    _pauseSharingState.value = PauseSharingState()
                    _exploring.value = false
                    _memoryReady.value = false
                    memoryJob?.cancel()
                    _memory.value = null
                    explicitNavigationJob?.cancel()
                    cancelHighlightJump()
                    clearPendingResize()
                    invalidateDomAnchor()
                }
            }
        }
    }

    private val _placesError = MutableStateFlow(false)
    val placesError = _placesError.asStateFlow()
    private val _placesBusy = MutableStateFlow(false)
    val placesBusy = _placesBusy.asStateFlow()
    val savedPlaces = kotlinx.coroutines.flow.combine(editionKey, _memoryScope, preferencesStore.savedPlaces.revision) { key, owner, _ ->
        if (key == null) emptyList() else preferencesStore.savedPlaces.places(key, owner)
    }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

    fun savePlace(name: String, existing: io.theficos.ereader.reader.ReaderPlace? = null) {
        if (name.isBlank() || suppressLocatorPublishing || highlightProgressBlocked) return
        val locator = existing?.locator ?: recreationLocator()?.let(ProgressTracker::serialize)
        changePlaces { key, owner ->
            if (existing != null) preferencesStore.savedPlaces.rename(key, owner, existing.id, name)
            else preferencesStore.savedPlaces.save(key, owner, name, checkNotNull(locator))
        }
    }

    fun removePlace(id: String) = changePlaces { key, owner -> preferencesStore.savedPlaces.remove(key, owner, id) }

    /** Undoes [removePlace]. */
    fun restorePlace(place: io.theficos.ereader.reader.ReaderPlace) = changePlaces { key, owner ->
        preferencesStore.savedPlaces.save(key, owner, place.name, place.locator, place.id)
    }

    private fun changePlaces(change: (key: String, owner: String) -> Unit) {
        val key = editionKey.value ?: return
        val owner = loadedAccount ?: return
        if (owner != accountKey() || _placesBusy.value) return
        _placesBusy.value = true
        _placesError.value = false
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { change(key, owner) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { _placesError.value = true }
            finally { _placesBusy.value = false }
        }
    }

    /** False when the jump did not start, because of the bookmark or of what the page is doing. */
    fun explorePlace(place: io.theficos.ereader.reader.ReaderPlace): Boolean =
        ProgressTracker.parseOrNull(place.locator)?.let(::explore) == true

    private var pauseSharing: PauseNoteSharing? = null
    private val _pauseSharingState = MutableStateFlow(PauseSharingState())
    val pauseSharingState = _pauseSharingState.asStateFlow()
    fun sharePauseNote(enabled: Boolean) { if (!enabled || !_memoryBusy.value) pauseSharing?.setEnabled(enabled) }
    fun retryPauseSharing() { pauseSharing?.synchronize() }
    fun replaceSharedPause() { if (!_memoryBusy.value) pauseSharing?.synchronize(forceLocal = true) }
    fun useSharedPause() { if (!_memoryBusy.value) pauseSharing?.useRemote() }

    private fun attachPauseSharing(hash: String?, owner: String) {
        val client = pauseClient ?: return
        val key = hash ?: return
        val dao = bookmarks ?: return
        val sharing = PauseNoteSharing(key, owner, preferencesStore.pauseSharingPreferences, viewModelScope,
            isCurrent = { loadedAccount == owner && accountKey() == owner },
            get = { client.get(key) }, put = { revision, bookmark -> client.put(key, revision, bookmark) },
            applyRemote = { remote ->
                check(loadedAccount == owner && accountKey() == owner)
                if (remote == null) dao.remove(key, owner)
                else dao.save(io.theficos.ereader.data.local.db.MemoryBookmark(key, owner, remote.locator, remote.note, remote.passage, nowMs()))
            })
        pauseSharing = sharing
        viewModelScope.launch { sharing.state.collect { if (loadedAccount == owner && accountKey() == owner && pauseSharing === sharing) _pauseSharingState.value = it } }
    }

    /** Existing notes keep their original anchor; replacement at the live point is deliberate. */
    fun saveMemory(note: String, atCurrentPoint: Boolean = false) {
        if (note.codePointCount(0, note.length) > 4000) { _memoryError.value = true; return }
        val dao = bookmarks ?: return
        if (!_memoryReady.value || _memoryBusy.value || pauseSharing?.state?.value?.busy == true) return
        val owner = loadedAccount ?: return
        if (owner != accountKey()) return
        _memoryBusy.value = true
        viewModelScope.launch {
            _memoryError.value = false
            runCatching {
                check(docs.findById(documentId) != null)
                check(!highlightProgressBlocked && _jumpingHighlight.value == null)
                val existing = _memory.value
                val saved = existing?.locator?.let(ProgressTracker::parseOrNull)
                // Corrupt notes remain readable/removable. Never silently replace their anchor.
                check(existing == null || saved != null || atCurrentPoint)
                check(!suppressLocatorPublishing)
                val live = _currentLocator.value
                val generation = anchorGeneration
                val locator = if (existing != null && !atCurrentPoint) saved else {
                    val dom = if (!suppressLocatorPublishing) runCatching { readDomAnchor(navigator) }.getOrNull() else null
                    check(!suppressLocatorPublishing && live == _currentLocator.value && generation == anchorGeneration)
                    live?.let { resizeAnchor(it, dom) }
                }
                check(locator != null)
                val open = _state.value as? ReaderUiState.Open
                check(open?.publication?.readingOrder?.any {
                    it.href.toString().substringBefore('#') == locator.href.toString().substringBefore('#')
                } == true)
                val passage = if (existing != null && !atCurrentPoint) existing.passage else
                    listOfNotNull(locator.text.before, locator.text.highlight, locator.text.after)
                        .joinToString(" ").trim().take(1500)
                check(owner == accountKey() && !highlightProgressBlocked && _jumpingHighlight.value == null)
                dao.save(io.theficos.ereader.data.local.db.MemoryBookmark(checkNotNull(editionKey.value), owner,
                    ProgressTracker.serialize(locator), note.trim(), passage, nowMs()))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                _memoryError.value = true
            }
            _memoryBusy.value = false
        }
    }

    fun removeMemory() {
        if (_memoryBusy.value || pauseSharing?.state?.value?.busy == true) return
        val owner = loadedAccount ?: return
        if (owner != accountKey()) return
        _memoryBusy.value = true
        viewModelScope.launch {
            _memoryError.value = false
            try { editionKey.value?.let { bookmarks?.remove(it, owner) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { _memoryError.value = true }
            finally { _memoryBusy.value = false }
        }
    }

    fun memoryLocator(): Locator? {
        if (loadedAccount != accountKey()) return null
        val locator = _memory.value?.locator?.let(ProgressTracker::parseOrNull) ?: return null
        val publication = (_state.value as? ReaderUiState.Open)?.publication ?: return null
        return locator.takeIf { publication.readingOrder.any { link ->
            link.href.toString().substringBefore('#') == locator.href.toString().substringBefore('#')
        } }
    }

    fun returnToMemory() { memoryLocator()?.let(::goTo) }

    // Trigger only on a local commit while reading, never on a sync or reopening a finished book.
    private val _finishedHere = MutableStateFlow(false)
    internal val finishedHere = _finishedHere.asStateFlow()

    private val tracker = ProgressTracker(
        save = { position ->
            progress.save(position)
            if (position.finishedAt != null && !_finishedHere.value && accountKey() == readerOwner) {
                val opened = _state.value as? ReaderUiState.Open
                if (opened != null && opened.savedProgress?.finishedAt == null) _finishedHere.value = true
            }
            // Readium also opens books for previews. Only committed reading progress counts.
            if (position.percent > 0.0001) {
                (_state.value as? ReaderUiState.Open)?.document?.identity?.contentHash?.let(onReadingStarted)
            }
        },
        scope = viewModelScope,
        observeAnchor = ::observeProgressAnchor,
        writeScope = writeScope ?: viewModelScope,
        afterCommit = enqueueAfterCommit,
        onSaveError = { failure ->
            android.util.Log.w("Reader", "Could not commit position or queue sync: ${failure.javaClass.simpleName}")
            highlighting.notify(uiText(R.string.reader_progress_save_failed))
        },
    )

    private suspend fun observeProgressAnchor(locator: Locator): Locator? {
        val driver = highlightNavigator ?: return null
        val generation = domAnchorGeneration
        val viewportGeneration = anchorGeneration
        fun isCurrent() = !suppressLocatorPublishing && !highlightProgressBlocked &&
            loadedAccount == accountKey() && driver === highlightNavigator &&
            generation == domAnchorGeneration && viewportGeneration == anchorGeneration &&
            _currentLocator.value == locator && driver.currentLocator == locator
        if (!isCurrent()) return null
        val observed = driver.observeProgress()
        return observed?.takeIf { isCurrent() }
    }

    private var navigator: EpubNavigatorFragment? = null

    fun bindNavigator(nav: EpubNavigatorFragment?) {
        if (navigator !== nav) {
            readingGesture = false
            explicitNavigationJob?.cancel()
            cancelHighlightJump()
        }
        navigator = nav
        if (nav == null) {
            anchorRestoreJob?.cancel()
            paginationRestoreJob?.cancel()
        }
        else if (finalRestoreRequested && !_anchorRecovery.value) completeViewportResize()
        else if (preferenceReflowPending) schedulePreferenceReanchor()
    }

    internal fun recognizeReadingGesture() {
        if (positionGate.mayPublish) readingGesture = true
        // Readium owns swipes and continuous scrolling. A genuine movement
        // gesture escapes the reflow pin even within the same long paragraph.
        reflowProgressAnchor = null
        _seekOrigin.value = null
        session.onGesture()
        finishFromLastPage()
    }

    private var lastPageJob: Job? = null

    /**
     * On the last page a page turn moves nothing, so Readium reports nothing. After a jump there,
     * which does not finish a book, that gesture is what says the reader has read it.
     */
    private fun finishFromLastPage() {
        val page = _currentLocator.value ?: return
        if (lastPageJob?.isActive == true || !tracker.wouldFinish(page)) return
        lastPageJob = viewModelScope.launch {
            delay(PAGE_TURN_SETTLE_MS)
            if (_currentLocator.value == page) emitReadingProgress(page)
        }
    }

    fun pageForward() {
        recognizeReadingGesture()
        viewModelScope.launch { navigator?.goForward() }
    }

    fun pageBackward() {
        recognizeReadingGesture()
        viewModelScope.launch { navigator?.goBackward() }
    }

    fun goTo(locator: Locator) = navigateTo(locator)

    /** A highlight transaction must finish its rollback before another deliberate jump lands. */
    private fun navigateTo(target: Locator, onArrived: () -> Unit = {}) {
        _seekOrigin.value = null
        val rollback = highlightJumpJob
        cancelHighlightJump()
        clearPendingResize()
        invalidateDomAnchor()
        explicitNavigationJob?.cancel()
        explicitNavigationJob = viewModelScope.launch {
            rollback?.join()
            if (highlightProgressBlocked || highlightNavigator?.let { it.isAlive && !it.safeToPublish } == true) return@launch
            session.onJump()
            readingGesture = false
            if (navigateExplicit(navigator, target) && accountKey() == readerOwner) {
                _currentLocator.value = target
                emitReadingProgress(target, jump = true)
                onArrived()
            }
        }
    }

    // Reading on does not answer the question, so only the reader's choice takes it away.
    private val _previousPosition = MutableStateFlow<Progress?>(null)
    val previousPosition = _previousPosition.asStateFlow()

    fun resolvePreviousPosition(restore: Boolean) {
        val previous = _previousPosition.value ?: return
        if (loadedAccount != accountKey()) return
        if (restore) {
            val target = ProgressTracker.parseOrNull(previous.locator) ?: return
            if (navigator == null || !positionGate.mayPublish) return
            navigateTo(target) { _previousPosition.value = null }
        } else {
            _previousPosition.value = null
            viewModelScope.launch { progress.dismissSuperseded(documentId) }
        }
    }

    private var loadJob: Job? = null
    private val accountChanged = ReaderUiState.Error(uiText(R.string.reader_account_changed), canRetry = false)

    /** Each holds its file open until it is closed. */
    private val openBooks = ConcurrentLinkedQueue<Publication>()

    fun load() {
        if (_state.value is ReaderUiState.Open || loadJob?.isActive == true) return
        _state.value = ReaderUiState.Loading
        loadJob = viewModelScope.launch {
            val doc = docs.findById(documentId) ?: run {
                _state.value = ReaderUiState.Error(uiText(R.string.common_document_not_found))
                return@launch
            }
            editionKey.value = doc.identity.contentHash
            val publication = runCatching {
                // Leaving meanwhile must not lose a book that has just been opened.
                withContext(NonCancellable) { openPublication(doc).also { openBooks += it } }
            }.getOrElse { failure ->
                val missing = withContext(Dispatchers.IO) { !File(doc.localPath).exists() }
                android.util.Log.w("Reader", "Could not open the book: ${failure.javaClass.simpleName}, file missing: $missing")
                _state.value = ReaderUiState.Error(
                    uiText(if (missing) R.string.reader_file_missing else R.string.common_failed_to_open_book))
                return@launch
            }
            ensureActive()
            val owner = readerOwner
            if (owner != accountKey()) {
                _state.value = accountChanged
                closeBooks()
                return@launch
            }
            loadedAccount = owner
            _memoryScope.value = owner
            attachPauseSharing(doc.identity.contentHash, owner)
            memoryJob?.cancel()
            _memory.value = null
            _memoryReady.value = false
            memoryJob = viewModelScope.launch {
                doc.identity.contentHash?.let { bookmarks?.observe(it, owner) }?.collect {
                    if (loadedAccount == owner && accountKey() == owner) {
                        _memory.value = it
                        pauseSharing?.localChanged(it?.let { note -> io.theficos.ereader.data.library.SharedPauseBookmark(note.locator, note.note, note.passage) })
                        _memoryReady.value = true
                    }
                }
            }
            val savedProgress = progress.get(doc.id)
            val previous = progress.superseded(doc.id)
            if (loadedAccount != owner || accountKey() != owner) {
                _state.value = accountChanged
                closeBooks()
                return@launch
            }
            _previousPosition.value = previous?.takeIf { point ->
                val href = ProgressTracker.parseOrNull(point.locator)?.href?.toString()?.substringBefore('#')
                href != null && publication.readingOrder.any { it.href.toString().substringBefore('#') == href }
            }
            // The question shows with the controls, so they stay until the reader hides them.
            if (_previousPosition.value != null) keepChrome()
            val initialLocator = savedProgress?.locator?.let { ProgressTracker.parseOrNull(it) }
            val lastSpineHref = publication.readingOrder.lastOrNull()?.url()
            // Before the book shows as open: a position reported from then on has to be kept.
            tracker.attach(
                documentId = doc.id,
                lastSpineHref = lastSpineHref,
                initialFinishedAt = savedProgress?.finishedAt,
            )
            _currentLocator.value = initialLocator
            _state.value = ReaderUiState.Open(doc, publication, initialLocator, savedProgress)
            highlighting.attach(doc)
            initialLocator?.locations?.totalProgression?.let(session::onPosition)
            if (stats != null) {
                statsBook = StatsBook(doc.statsKey, doc.title, doc.author)
                if (inForeground) session.begin()
                val key = statsBook!!.key
                viewModelScope.launch(Dispatchers.Default) {
                    runCatching { stats.ensureWordCount(key) { countWords(publication) } }
                        .onFailure { if (it is CancellationException) throw it }
                }
            }
            positionsJob?.cancel()
            _positions.value = null
            positionsJob = viewModelScope.launch {
                val computed = runCatching {
                    withContext(Dispatchers.Default) { publication.positions() }
                }.getOrDefault(emptyList<Locator>())
                session.maxStep = ReadingSessionRecorder.maxStepFor(computed.size)
                _positions.value = computed
            }
        }
    }

    private fun emitReadingProgress(locator: Locator, jump: Boolean = false) {
        if (!positionGate.mayPublish || readerOwner != accountKey()) return
        tracker.record(locator, jump)
        _locatorUpdates.tryEmit(locator)
    }

    // Readium immediately replays currentLocator on bind. A passive restoration or reflow
    // can refine the HUD, but has no user timestamp and must not clear an abandoned flag.
    private var readingGesture = false

    fun onNavigatorPosition(locator: Locator) {
        if (!readingGesture) {
            if (!suppressLocatorPublishing && !highlightProgressBlocked) {
                _currentLocator.value = locator
                locator.locations.totalProgression?.let(session::onPosition)
                refreshDomAnchor()
            }
            return
        }
        publishLocator(locator)
    }

    fun publishLocator(locator: Locator, jump: Boolean = false) {
        if (suppressLocatorPublishing || highlightProgressBlocked) return
        _currentLocator.value = locator
        locator.locations.totalProgression?.let(session::onPosition)
        val anchor = reflowProgressAnchor
        if (anchor != null && locator.href == anchor.href && nowMs() < anchorPinnedUntil) {
            val nav = navigator
            val generation = anchorGeneration
            viewModelScope.launch {
                val stillOnAnchor = try {
                    withTimeoutOrNull(ANCHOR_OBSERVATION_TIMEOUT_MS) { verifyAnchor(nav, anchor, preferences.value) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (stillOnAnchor == false && !suppressLocatorPublishing && !highlightProgressBlocked &&
                    reflowProgressAnchor === anchor && generation == anchorGeneration &&
                    navigator === nav && _currentLocator.value == locator) {
                    reflowProgressAnchor = null
                    emitReadingProgress(locator, jump)
                }
            }
        } else {
            reflowProgressAnchor = null
            emitReadingProgress(locator, jump)
        }
        refreshDomAnchor()
    }

    /**
     * Keeps [domAnchor] tracking the page on screen.
     *
     * Asking Readium costs a round trip into the WebView's JavaScript, which is far too slow to
     * do at the moment a rotation starts — the answer would come back describing the page after
     * re-pagination, which is the one thing it must not be. So it is kept warm instead, refreshed
     * whenever Readium reports a settled position, and read synchronously when the resize arms.
     *
     * Both guards here exist to keep a rotation from rewriting the anchor, which is the failure
     * that made rotation drift compound. Which element anchors a page depends on the page's
     * shape: a tall portrait column starts several paragraphs where a short landscape one starts
     * a single paragraph, so reading the anchor in the orientation the reader is only passing
     * through replaces it with an earlier one, and the return leg dutifully honours that. Turning
     * a page moves the reader; rotating the device does not.
     */
    private fun refreshDomAnchor() {
        if (nowMs() < anchorPinnedUntil) return
        val generation = domAnchorGeneration
        val point = _currentLocator.value
        viewModelScope.launch {
            val nav = navigator
            val dom = runCatching { readDomAnchor(nav) }.getOrNull()
            // A resize may have armed while that round trip was in flight, in which case the
            // answer describes the re-paginated page. Drop it and keep the pre-resize anchor.
            if (!suppressLocatorPublishing && !highlightProgressBlocked && generation == domAnchorGeneration &&
                point == _currentLocator.value && nowMs() >= anchorPinnedUntil) domAnchor = dom
        }
    }

    private val _anchorRecovery = MutableStateFlow(false)
    val anchorRecovery = _anchorRecovery.asStateFlow()
    private var finalRestoreRequested = false
    private var anchorRestoreJob: Job? = null
    private var paginationRestoreJob: Job? = null
    private var preferenceCaptureJob: Job? = null
    private val pendingPreferenceTarget = MutableStateFlow<ReaderPreferences?>(null)
    internal val preferenceDraft = pendingPreferenceTarget.asStateFlow()
    private var preferenceReflowPending = false
    private var preferenceReflowJob: Job? = null
    private var anchorGeneration: Long = 0
    private var pendingRotationAnchor: Locator? = null
    private var suppressLocatorPublishing: Boolean
        get() = positionGate.held(ReadingPositionGate.Hold.LAYOUT)
        set(value) { positionGate.set(ReadingPositionGate.Hold.LAYOUT, value) }
    private var viewportSize: Pair<Int, Int>? = null
    private var domAnchor: Locator? = null
    private var domAnchorGeneration = 0L
    private var anchorPinnedUntil: Long = 0L
    private var reflowProgressAnchor: Locator? = null

    /**
     * Reports the reader viewport's measured size, on every layout pass.
     *
     * Any change in that size re-paginates Readium's WebView, after which Readium reports
     * whatever text happened to land on screen. Nothing marks that locator as junk, so left
     * alone it is published to the HUD and written over the reader's saved position — the
     * reader comes back to the wrong page and stays there.
     *
     * Everything else here arms the re-anchor by naming a cause: [beginViewportResize] is
     * called from `MainActivity.onConfigurationChanged` for rotation, and from the
     * full-screen-reading toggle. Issue #95 was a resize nobody had named, so this arms on
     * the effect instead — the measured size — and covers causes we haven't thought of.
     * (It only sees resizes of the Compose node; one that happens further down, inside
     * Readium's own view tree, is invisible here. See `shouldApplyInsetsPadding` in
     * ReaderScreen for the one that bit us.)
     *
     * The first report just establishes the baseline; the WebView is created at that size, so
     * there is nothing to re-anchor. Zero sizes (pre-layout, or a detached view) are ignored
     * so they never read as a resize in either direction.
     */
    fun onViewportChanged(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val previous = viewportSize
        viewportSize = width to height
        if (previous == null || previous == viewportSize) return
        if (_jumpingHighlight.value != null) {
            highlightNavigator?.viewportChanged()
        }
        beginViewportResize()
    }

    /**
     * Forgets where the page on screen begins, because the reader is being sent elsewhere.
     *
     * [domAnchor] describes the page being left. Until Readium reports the one being arrived at,
     * a resize landing in between would otherwise fold that stale element into the new locator
     * and send the reader straight back to the page they just jumped away from.
     */
    private fun invalidateDomAnchor() {
        domAnchorGeneration++
        domAnchor = null
    }

    // Called from MainActivity.onBeforeReaderConfigChange — runs BEFORE the Activity dispatches
    // the configuration change down to fragments. Snapshots where the reader is into
    // pendingRotationAnchor and gates publishLocator so Readium's post-resize drifted emissions
    // cannot overwrite it.
    fun beginViewportResize() {
        readingGesture = false
        // A single rotation arms this several times over — MainActivity as the configuration
        // change is dispatched, then onViewportChanged as the measured size follows. Only the
        // first of those still sees the page the reader is leaving, so it wins.
        if (pendingRotationAnchor == null) {
            val live = _currentLocator.value ?: return
            anchorGeneration++
            _anchorRecovery.value = false
            finalRestoreRequested = false
            pendingRotationAnchor = resizeAnchor(live, domAnchor)
            suppressLocatorPublishing = true
        }
        // Protect the original committed point before cancelling highlight staging/rollback.
        if (_jumpingHighlight.value != null) cancelHighlightJump()
    }

    /**
     * Puts the reader back on the anchored page, and stays armed. Called from the Readium
     * pagination listener on every re-pagination while a resize is in flight; a no-op when no
     * resize is pending, so it is safe on every page turn.
     *
     * Re-pagination arrives in steps, and anchoring on the first one is not enough: wired that
     * way, and with everything else here unchanged, rotation still landed on the wrong page and
     * did so inconsistently, the same start position coming back two different ways. Readium
     * scrolls to an anchor by snapping the element's offset to a page boundary, using a page
     * width it caches in JavaScript and only recomputes when it is told the viewport moved, so
     * an early re-anchor is measuring against a grid that is still the old one. Re-anchoring on
     * every step and once more when the size stops changing ([completeViewportResize]) gives the
     * settled layout the last word.
     *
     * Repeating this is only safe because the anchor is a DOM element: it lands in the same place
     * however many times it is used. The progression fraction this used to carry was consumed a
     * little by every application, which is why it could only ever be applied once.
     */
    fun reanchorViewport() {
        if (_jumpingHighlight.value != null || highlightProgressBlocked) return
        val anchor = pendingRotationAnchor ?: return
        if (_anchorRecovery.value) return
        if (finalRestoreRequested) {
            completeViewportResize()
            return
        }
        paginationRestoreJob?.cancel()
        paginationRestoreJob = viewModelScope.launch { tryRestore(anchor) }
        if (preferenceReflowPending) schedulePreferenceReanchor()
    }

    private suspend fun tryRestore(anchor: Locator): Boolean = try {
        restoreNavigator(navigator, anchor)
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }

    // Both viewport and preference reflows share bounded final restoration. Keeping the anchor
    // after a failed go is safe only if readiness callbacks/retries can eventually release it.
    fun completeViewportResize() {
        val anchor = pendingRotationAnchor ?: return
        finalRestoreRequested = true
        if (highlightProgressBlocked || _jumpingHighlight.value != null) return
        if (_anchorRecovery.value || anchorRestoreJob?.isActive == true) return
        val generation = anchorGeneration
        finalRestoreRequested = true
        paginationRestoreJob?.cancel()
        anchorRestoreJob = viewModelScope.launch {
            repeat(3) { attempt ->
                val requestedPreferences = preferences.value
                val accepted = tryRestore(anchor)
                val restored = accepted && try {
                    withTimeoutOrNull(ANCHOR_OBSERVATION_TIMEOUT_MS) {
                        verifyAnchor(navigator, anchor, requestedPreferences)
                    } == true
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (_: Exception) { false }
                if (generation != anchorGeneration || pendingRotationAnchor != anchor || highlightProgressBlocked) return@launch
                if (restored && preferences.value == requestedPreferences) {
                    pendingRotationAnchor = null
                    finalRestoreRequested = false
                    preferenceReflowPending = false
                    preferenceReflowJob?.cancel()
                    _anchorRecovery.value = false
                    anchorPinnedUntil = nowMs() + ANCHOR_PIN_MS
                    _currentLocator.value = anchor
                    // A layout-only change must not replace an already stored structural pin.
                    reflowProgressAnchor = anchor
                    suppressLocatorPublishing = false
                    return@launch
                }
                if (attempt < 2) delay(600)
            }
            // Never silently persist the drift. Offer deliberate retry/close recovery instead
            // of leaving a permanent, invisible progress lockout or retrying without a bound.
            if (generation == anchorGeneration && pendingRotationAnchor == anchor) {
                _anchorRecovery.value = true
            }
        }
    }

    fun retryViewportRestore() {
        anchorRestoreJob?.cancel()
        anchorRestoreJob = null
        _anchorRecovery.value = false
        completeViewportResize()
    }

    // Safety valve for the immersive decor-fits transitions: if a resize was armed
    // (beginViewportResize) but no re-pagination completed it — e.g. the reader is torn
    // down mid-transition — clear the anchor so publishing is never left suppressed.
    fun clearPendingResize() {
        preferenceCaptureJob?.cancel()
        pendingPreferenceTarget.value = null
        paginationRestoreJob?.cancel()
        anchorRestoreJob?.cancel()
        anchorRestoreJob = null
        finalRestoreRequested = false
        _anchorRecovery.value = false
        preferenceReflowPending = false
        preferenceReflowJob?.cancel()
        anchorGeneration++
        pendingRotationAnchor = null
        reflowProgressAnchor = null
        suppressLocatorPublishing = false
    }

    fun previewLocator(percent: Double): Locator? {
        val list = _positions.value ?: return null
        return locatorAtPercent(list, percent)
    }

    /** Where the slider was moved from, until the reader reads on or goes elsewhere. */
    private val _seekOrigin = MutableStateFlow<Locator?>(null)
    val seekOrigin = _seekOrigin.asStateFlow()

    fun seek(percent: Double) {
        val target = previewLocator(percent) ?: return
        if (navigator == null) return
        // A second drag corrects the first, so the page to return to stays the one being read.
        val origin = _seekOrigin.value ?: recreationLocator()
        navigateTo(target) { _seekOrigin.value = origin }
    }

    fun undoSeek() { _seekOrigin.value?.let(::goTo) }

    fun forgetSeek() { _seekOrigin.value = null }

    /** Closes the files once [readers] have ended, which can be after this view model is gone. */
    private fun closeBooks(readers: Job? = null) {
        CoroutineScope(Dispatchers.IO).launch {
            readers?.join()
            generateSequence(openBooks::poll).forEach { runCatching { it.close() } }
        }
    }

    override fun onCleared() {
        explorationJob?.cancel()
        bookSearch.cancel()
        positionsJob?.cancel()
        memoryJob?.cancel()
        preferenceReflowJob?.cancel()
        anchorRestoreJob?.cancel()
        paginationRestoreJob?.cancel()
        preferenceCaptureJob?.cancel()
        explicitNavigationJob?.cancel()
        highlightJumpJob?.cancel()
        session.end()
        tracker.flushForSync()
        tracker.detach()
        closeBooks(readers = viewModelScope.coroutineContext[Job])
        super.onCleared()
    }
}

/**
 * How long the reading anchor is held after a viewport resize completes, covering Readium's own
 * delayed report of where it landed. Long enough for that report (about half a second in
 * practice), short enough that a page the reader turns to just after a rotation still registers.
 */
private const val ANCHOR_PIN_MS = 1_500L

/** Long enough for Readium to report the page a gesture turned to. */
private const val PAGE_TURN_SETTLE_MS = 1_000L
private const val ANCHOR_OBSERVATION_TIMEOUT_MS = 1_500L

sealed interface ReaderUiState {
    data object Loading : ReaderUiState
    data class Error(val message: UiText, val canRetry: Boolean = true) : ReaderUiState
    data class Open(
        val document: Document,
        val publication: Publication,
        val initialLocator: Locator?,
        val savedProgress: Progress?,
    ) : ReaderUiState
}

/**
 * Asks the navigator where the page on screen begins in the DOM.
 *
 * Runs [PAGE_START_ANCHOR_JS] in the current resource's web view and stamps the answer with that
 * resource's href, so a stale anchor can be rejected later if the reader has moved on to another
 * chapter. Falls back to Readium's own `firstVisibleElementLocator()` whenever the script
 * declines to answer: a page with nothing starting on it, or a layout the script bows out of.
 * That fallback anchors slightly earlier than the reader actually is — the very thing the script
 * exists to improve on — but it is still an exact DOM anchor, so it costs at most a one-off
 * shift rather than the compounding walk the progression fraction caused.
 */
private suspend fun readPageStartAnchor(navigator: EpubNavigatorFragment?): Locator? {
    val nav = navigator ?: return null
    val current = nav.currentLocator.value
    val expectedHref = current.href.toString()
    val primary = evaluateReaderJavascript(nav, PAGE_START_ANCHOR_JS, expectedHref) ?: return null
    if (nav.currentLocator.value.href.toString().substringBefore('#') != expectedHref.substringBefore('#')) return null
    val fromScript = parsePageStartAnchor(primary.value, current.href, current.mediaType)
    if (fromScript != null) return fromScript
    val fallback = evaluateReaderJavascript(nav, "readium.findFirstVisibleLocator();", expectedHref) ?: return null
    if (nav.currentLocator.value.href.toString().substringBefore('#') != expectedHref.substringBefore('#')) return null
    // The DOM URL envelope has already proved which publication resource supplied this value.
    // Readium's JS locator omits the publication href, so bind it only after that proof.
    return runCatching {
        Locator.fromJSON(org.json.JSONObject(fallback.value))?.copy(href = current.href, mediaType = current.mediaType)
    }.getOrNull() ?: current.takeIf { it.text.highlight.isNullOrBlank() }
}
