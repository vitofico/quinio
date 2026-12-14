package io.theficos.ereader.ui.stats

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.ui.reader.RecordedSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ReadingStatsRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val repository = ReadingStatsRepository(
        db.readingSessionDao(),
        context.getSharedPreferences("stats-test", Context.MODE_PRIVATE),
        scope,
    )
    private val book = StatsBook("hash", "Book", null)
    private val session = RecordedSession(startedAt = 0, endedAt = 60_000, utcOffsetSeconds = 0, progressionRead = 0.01)

    /** The background writes [ReadingStatsRepository.record] started, finished. */
    private fun writes(): List<Job> = scope.coroutineContext[Job]!!.children.toList().also { jobs ->
        runBlocking { jobs.forEach { it.join() } }
    }

    @After fun cleanup() {
        if (db.isOpen) db.close()
    }

    @Test fun `opting out during a delayed checkpoint commit cannot resurrect the draft after reenable`() = runBlocking {
        val raw = context.getSharedPreferences("delayed-stats-test", Context.MODE_PRIVATE)
        raw.edit().clear().commit()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val delayed = object : android.content.SharedPreferences by raw {
            override fun edit(): android.content.SharedPreferences.Editor {
                val delegate = raw.edit()
                return object : android.content.SharedPreferences.Editor by delegate {
                    var checkpoint = false
                    override fun putString(key: String?, value: String?): android.content.SharedPreferences.Editor {
                        checkpoint = key?.startsWith("session_draft:") == true
                        delegate.putString(key, value)
                        return this
                    }
                    override fun commit(): Boolean {
                        if (checkpoint) {
                            entered.countDown()
                            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                        }
                        return delegate.commit()
                    }
                }
            }
        }
        val repo = ReadingStatsRepository(db.readingSessionDao(), delayed, scope)
        repo.setRecording(true)
        repo.checkpoint(book, session)
        check(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        repo.setRecording(false)
        repo.setRecording(true)
        release.countDown()
        writes()
        assertThat(raw.all.keys.none { it.startsWith("session_draft:") }).isTrue()
        ReadingStatsRepository(db.readingSessionDao(), raw, scope)
        writes()
        assertThat(db.readingSessionDao().observeAll().first()).isEmpty()
    }

    @Test fun `a checkpoint recovers exactly once without credit for time away`() = runBlocking {
        repository.setRecording(true)
        repository.checkpoint(book, session)
        writes()
        assertThat(repository.sessions.first()).isEmpty()
        val prefs = context.getSharedPreferences("stats-test", Context.MODE_PRIVATE)
        ReadingStatsRepository(db.readingSessionDao(), prefs, scope)
        writes()
        assertThat(repository.sessions.first().single().activeSeconds).isEqualTo(60)
        ReadingStatsRepository(db.readingSessionDao(), prefs, scope)
        writes()
        assertThat(repository.sessions.first()).hasSize(1)
        assertThat(prefs.all.keys.none { it.startsWith("session_draft:") }).isTrue()
    }

    @Test fun `closing a checkpointed session stores its final duration once and disabled recording drops drafts`() = runBlocking {
        repository.setRecording(true)
        repository.checkpoint(book, session)
        writes()
        repository.record(book, session.copy(endedAt = 120_000))
        writes()
        assertThat(repository.sessions.first().single().activeSeconds).isEqualTo(120)
        repository.checkpoint(book.copy(key = "other"), session)
        writes()
        repository.setRecording(false)
        writes()
        repository.setRecording(true)
        ReadingStatsRepository(db.readingSessionDao(), context.getSharedPreferences("stats-test", Context.MODE_PRIVATE), scope)
        writes()
        assertThat(repository.sessions.first()).hasSize(1)
    }

    @Test fun `an owner pinned sink keeps a completed session with its original account`() = runBlocking {
        val owner = kotlinx.coroutines.flow.MutableStateFlow<String?>("a")
        val repo = ReadingStatsRepository(db.readingSessionDao(), context.getSharedPreferences("owner-test", Context.MODE_PRIVATE), scope, owner)
        repo.setRecording(true)
        val pinned = repo.forCurrentOwner()
        owner.value = "b"
        pinned.record(book, session)
        writes()
        assertThat(db.readingSessionDao().forOwner("a")).hasSize(1)
        assertThat(db.readingSessionDao().forOwner("b")).isEmpty()
    }

    @Test fun `with recording off a session is dropped and no word count is made`() = runBlocking {
        repository.setRecording(false)
        var counts = 0
        repository.record(book, session)
        repository.ensureWordCount(book.key) { counts++; 1_000L }
        writes()

        assertThat(repository.sessions.first()).isEmpty()
        assertThat(repository.wordCounts.first()).isEmpty()
        assertThat(counts).isEqualTo(0)
    }

    @Test fun `with recording on the session is stored with its words`() = runBlocking {
        repository.setRecording(true)
        repository.ensureWordCount(book.key) { 100_000L }
        repository.record(book, session)
        writes()

        assertThat(repository.sessions.first().single().wordsRead).isEqualTo(1_000L)
    }

    @Test fun `a failed write is logged, not thrown`() = runBlocking {
        repository.setRecording(true)
        db.close()
        repository.record(book, session)
        assertThat(writes().none { it.isCancelled }).isTrue()
        repository.clear()
    }

    @Test fun clearRequiresOriginalOwnerAndPreservesUnrelatedDraftsAndHistory() = runBlocking {
        val prefs = context.getSharedPreferences("stats-clear-owner", Context.MODE_PRIVATE)
        val owner = kotlinx.coroutines.flow.MutableStateFlow<String?>("first")
        val repo = ReadingStatsRepository(db.readingSessionDao(), prefs, scope, owner)
        repo.setRecording(true)
        writes()
        listOf(null, "first", "second").forEach { account ->
            repo.forOwner(account).record(book, session)
            repo.forOwner(account).checkpoint(book, session.copy(startedAt = 120_000L, endedAt = 180_000L))
        }
        writes()
        owner.value = "second"
        assertThat(repo.clearLocal("first")).isFalse()
        assertThat(db.readingSessionDao().observeAll().first()).hasSize(3)
        assertThat(repo.clearLocal("second")).isTrue()
        assertThat(db.readingSessionDao().observeAll().first().single().owner).isEqualTo("first")
        val remaining = prefs.all.filterKeys { it.startsWith("session_draft:") }.values.single() as String
        assertThat(org.json.JSONObject(remaining).getString("owner")).isEqualTo("first")
    }
}
