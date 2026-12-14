package io.theficos.ereader.ui.stats

import android.content.SharedPreferences
import android.util.Log
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.core.model.Progress
import io.theficos.ereader.data.local.db.BookProgressRow
import io.theficos.ereader.data.local.db.BookWordCountEntity
import io.theficos.ereader.data.local.db.ReadingSessionDao
import io.theficos.ereader.data.local.db.ReadingSessionEntity
import io.theficos.ereader.ui.reader.RecordedSession
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** The book a session belongs to: its content hash, and its title and author as they were. */
data class StatsBook(val key: String, val title: String, val author: String?)

/** The key a book's sessions are stored under: its content, so a re-added copy still matches. */
val Document.statsKey: String get() = identity.contentHash ?: "document:$id"

/** What the reader hands its finished sessions to. */
interface ReadingStatsSink {
    val recordingEnabled: StateFlow<Boolean>? get() = null
    fun forCurrentOwner(): ReadingStatsSink = this
    fun checkpoint(book: StatsBook, session: RecordedSession) {}
    suspend fun stoppingRange(bookKey: String, fraction: Double): IntRange? = null
    /** Stores [session] in the background, unless recording is off. Returns at once. */
    fun record(book: StatsBook, session: RecordedSession)

    /** Counts the book's words with [count] the first time it is opened. */
    suspend fun ensureWordCount(bookKey: String, count: suspend () -> Long?)
}

/**
 * Reading statistics on this device: the sessions the reader recorded, the word counts their
 * speeds come from, and the "Record reading statistics" setting (on unless turned off).
 * Writes run on [scope], an application scope, so a session ended by closing the book is
 * still stored after the reader's view model has gone.
 */
class ReadingStatsRepository(
    private val dao: ReadingSessionDao,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val owner: StateFlow<String?> = MutableStateFlow(null),
    private val progressScopes: Flow<String> = flowOf(""),
) : ReadingStatsSink {
    private val _recording = MutableStateFlow(prefs.getBoolean(KEY_RECORDING, true))
    val recording: StateFlow<Boolean> = _recording.asStateFlow()
    override val recordingEnabled: StateFlow<Boolean> get() = recording
    private val sessionWrites = Mutex()
    @Volatile private var recordingGeneration = 0L

    init { recoverDrafts() }

    val sessions: Flow<List<ReadingSessionEntity>> = combine(dao.observeAll(), owner) { rows, account ->
        rows.filter { it.owner == null || it.owner == account }
    }.distinctUntilChanged()
    val wordCounts: Flow<List<BookWordCountEntity>> = dao.observeWordCounts()
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val bookProgress: Flow<List<BookProgressRow>> = progressScopes.flatMapLatest { dao.observeBookProgress(it) }

    fun setRecording(on: Boolean) {
        recordingGeneration++
        prefs.edit().putBoolean(KEY_RECORDING, on).apply()
        _recording.value = on
        if (!on) {
            val oldDrafts = prefs.all.filterKeys { it.startsWith("session_draft:") }
            scope.launch(Dispatchers.IO) { sessionWrites.withLock {
                val editor = prefs.edit()
                // Clear only the old snapshots, leaving any later, newly enabled session.
                oldDrafts.forEach { (key, value) -> if (prefs.all[key] == value) editor.remove(key) }
                editor.commit()
            } }
        }
    }

    internal val sessionOwner get() = owner

    suspend fun clear() { clearLocal(owner.value) }

    /** Recheck after pending writes, and never resolve the target anew after confirmation. */
    internal suspend fun clearLocal(expectedOwner: String?, stillCurrent: () -> Boolean = { true }): Boolean =
        sessionWrites.withLock {
            if (owner.value != expectedOwner || !stillCurrent()) return@withLock false
            runCatching {
                dao.clearForOwner(expectedOwner)
                clearDrafts { draftOwner -> draftOwner == null || draftOwner == expectedOwner }
            }.onFailure { failed("clear", it) }.getOrDefault(false)
        }

    suspend fun removeSyncedSessions(owner: String, ids: List<Long>) = sessionWrites.withLock { dao.deleteOwnedSessions(owner, ids) }

    suspend fun unownedHistory(): List<ReadingSessionEntity> = dao.unownedHistory()
    suspend fun importHistory(ids: List<Long>, owner: String) = dao.importHistory(ids, owner)

    suspend fun assignHistory(account: String) = dao.assignUnowned(account)

    suspend fun syncableHistory(account: String): List<ReadingSessionEntity> = dao.forOwner(account)

    suspend fun clearSyncedHistory(account: String, cutoff: Long) = dao.clearSyncedHistory(account, cutoff)

    /** About how long the rest of the book with [bookKey] takes at the reader's pace. */
    fun secondsLeft(bookKey: String, progress: Flow<Progress?>): Flow<Long?> =
        combine(sessions, wordCounts, progress) { all, counts, current ->
            current ?: return@combine null
            secondsLeft(
                progress = BookProgressRow(bookKey, current.percent, current.finishedAt, current.abandonedAt),
                words = counts.firstOrNull { it.bookKey == bookKey }?.words,
                bookSessions = all.filter { it.bookKey == bookKey },
            )
        }.distinctUntilChanged()

    override fun forCurrentOwner(): ReadingStatsSink = forOwner(owner.value)

    fun forOwner(account: String?): ReadingStatsSink {
        return object : ReadingStatsSink {
            override val recordingEnabled: StateFlow<Boolean> get() = recording
            override fun record(book: StatsBook, session: RecordedSession) = recordFor(book, session, account)
            override fun checkpoint(book: StatsBook, session: RecordedSession) = checkpointFor(book, session, account)
            override suspend fun stoppingRange(bookKey: String, fraction: Double): IntRange? {
                if (!_recording.value || owner.value != account) return null
                val rows = if (account == null) dao.observeAll().first().filter { it.owner == null } else dao.forOwner(account)
                return stoppingMinutes(rows.filter { it.bookKey == bookKey }, fraction)
            }
            override suspend fun ensureWordCount(bookKey: String, count: suspend () -> Long?) = this@ReadingStatsRepository.ensureWordCount(bookKey, count)
        }
    }

    override fun record(book: StatsBook, session: RecordedSession) = recordFor(book, session, owner.value)
    override fun checkpoint(book: StatsBook, session: RecordedSession) = checkpointFor(book, session, owner.value)

    private fun draftKey(book: StatsBook, session: RecordedSession, account: String?) =
        "session_draft:" + JSONObject().put("book", book.key).put("start", session.startedAt).put("owner", account ?: JSONObject.NULL)

    private fun checkpointFor(book: StatsBook, session: RecordedSession, account: String?) {
        if (!_recording.value) return
        val generation = recordingGeneration
        scope.launch(Dispatchers.IO) {
            sessionWrites.withLock {
                if (!_recording.value || generation != recordingGeneration) return@withLock
                runCatching {
                    val json = JSONObject().put("book", book.key).put("title", book.title).put("author", book.author ?: JSONObject.NULL)
                        .put("owner", account ?: JSONObject.NULL).put("start", session.startedAt).put("end", session.endedAt)
                        .put("offset", session.utcOffsetSeconds).put("read", session.progressionRead).put("generation", generation)
                    val key = draftKey(book, session, account)
                    check(prefs.edit().putString(key, json.toString()).commit())
                    if (!_recording.value || generation != recordingGeneration) prefs.edit().remove(key).commit()
                }.onFailure { failed("checkpoint a session", it) }
            }
        }
    }

    private fun recordFor(book: StatsBook, session: RecordedSession, account: String?) {
        val generation = recordingGeneration
        scope.launch(Dispatchers.IO) {
            sessionWrites.withLock {
                if (!_recording.value || generation != recordingGeneration) return@withLock
                runCatching {
                    storeClosed(book, session, account)
                    prefs.edit().remove(draftKey(book, session, account)).commit()
                }.onFailure { failed("store a session", it) }
            }
        }
    }

    private suspend fun storeClosed(book: StatsBook, session: RecordedSession, account: String?) {
        if (dao.findSession(book.key, session.startedAt, account) != null) return
        val words = dao.wordCount(book.key)?.let { (session.progressionRead * it).roundToLong() }
        dao.insert(ReadingSessionEntity(
            bookKey = book.key, title = book.title, author = book.author,
            startedAt = session.startedAt, endedAt = session.endedAt, utcOffsetSeconds = session.utcOffsetSeconds,
            activeSeconds = session.activeSeconds, progressionRead = session.progressionRead, wordsRead = words, owner = account,
        ))
    }

    private fun recoverDrafts() {
        scope.launch(Dispatchers.IO) {
            sessionWrites.withLock {
                if (!_recording.value) { clearDrafts(); return@withLock }
                for ((key, value) in prefs.all.filterKeys { it.startsWith("session_draft:") }) {
                    runCatching {
                        val json = JSONObject(value as String)
                        val book = StatsBook(json.getString("book"), json.getString("title"), json.optString("author").takeUnless { json.isNull("author") })
                        val account = json.optString("owner").takeUnless { json.isNull("owner") }
                        val session = RecordedSession(json.getLong("start"), json.getLong("end"), json.getInt("offset"), json.getDouble("read"))
                        require(session.activeSeconds >= 30 && session.endedAt >= session.startedAt && session.progressionRead.isFinite())
                        storeClosed(book, session, account)
                        check(prefs.edit().remove(key).commit())
                    }.onFailure { failed("recover a session", it) }
                }
            }
        }
    }

    private fun clearDrafts(include: ((String?) -> Boolean)? = null): Boolean {
        val editor = prefs.edit()
        prefs.all.forEach { (key, value) ->
            if (!key.startsWith("session_draft:")) return@forEach
            if (include != null) {
                val json = runCatching { JSONObject(value as String) }.getOrNull() ?: return@forEach
                if (!include(json.optString("owner").takeUnless { json.isNull("owner") })) return@forEach
            }
            editor.remove(key)
        }
        return editor.commit()
    }

    override suspend fun ensureWordCount(bookKey: String, count: suspend () -> Long?) {
        if (!_recording.value || dao.wordCount(bookKey) != null) return
        val words = count() ?: return
        dao.saveWordCount(BookWordCountEntity(bookKey, words))
    }

    /** Statistics are a nicety: a full disk or a broken database must not take the app down. */
    private fun failed(what: String, error: Throwable) {
        if (error is CancellationException) throw error
        Log.w(TAG, "Could not $what", error)
    }

    private companion object {
        const val KEY_RECORDING = "record_reading_statistics"
        const val TAG = "ReadingStats"
    }
}
