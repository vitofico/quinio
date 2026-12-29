package io.theficos.ereader.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.Progress
import io.theficos.ereader.data.local.db.DocumentEntity
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.data.local.db.ProgressEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AccountProgressRepositoryTest {
    private lateinit var db: EReaderDatabase
    private val owner = MutableStateFlow("A")
    private lateinit var repository: ProgressRepository
    private lateinit var documents: DocumentRepository
    private var id = 0L
    @Before fun setup() = kotlinx.coroutines.runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EReaderDatabase::class.java)
            .allowMainThreadQueries().build().also { it.openHelper.writableDatabase }
        repository = ProgressRepository(db.progressDao(), { owner.value }, owner)
        documents = DocumentRepository(db.documentDao(), owner, removalScope = { owner.value })
        id = db.documentDao().insert(DocumentEntity(metadataId = null, contentHash = "hash", title = "Book", author = null,
            downloadUrl = "", localPath = "", coverPath = null, downloadedAt = 0))
    }
    @After fun cleanup() { db.close() }
    private fun row(scope: String, time: Long, locator: String = scope) = ProgressEntity(documentId = id,
        ownerScope = scope, locator = locator, percent = .5, updatedAt = time, localUpdatedAt = time, syncedAt = 0)

    @Test fun `guest work stays visible and local until deliberate import`() = runTest {
        db.progressDao().upsert(row("", 10, "guest"))
        assertThat(repository.get(id)?.locator).isEqualTo("guest")
        repository.save(Progress(id, "guest-turn", .6, 11))
        assertThat(db.progressDao().ownedBy("A")).isEmpty()
        assertThat(db.progressDao().ownedBy("").single().locator).isEqualTo("guest-turn")
        db.progressDao().importGuest("A", listOf(id))
        assertThat(db.progressDao().dirty("A").single().locator).isEqualTo("guest-turn")
        assertThat(db.progressDao().ownedBy("")).hasSize(1)
    }

    @Test fun `pinned reader writes remain with original owner after switch`() = runTest {
        db.progressDao().upsert(row("A", 10))
        val reader = repository.forCurrentOwner()
        owner.value = "B"
        reader.save(Progress(id, "A-late-save", .6, 10))
        assertThat(db.progressDao().ownedBy("B")).isEmpty()
        assertThat(db.progressDao().dirty("A").single().updatedAt).isEqualTo(11)
        assertThat(repository.get(id)).isNull()
    }

    @Test fun `bulk progress and stats select one visible owner per book`() = runTest {
        db.progressDao().upsert(row("", 5, "guest"))
        db.progressDao().upsert(row("A", 10))
        db.progressDao().upsert(row("B", 20))
        assertThat(repository.observeAll().first().getValue(id).locator).isEqualTo("A")
        assertThat(db.readingSessionDao().observeBookProgress("A").first()).hasSize(1)
        owner.value = "B"
        assertThat(repository.observeAll().first().getValue(id).locator).isEqualTo("B")
    }

    @Test fun `acknowledged restart preserves another owners library membership without progress`() = runTest {
        val doc = requireNotNull(documents.findById(id))
        val (scope, time) = repository.resetForDocument(id, 10)
        db.progressDao().markSyncedIfUnchanged(requireNotNull(db.progressDao().findByDocument(id, scope)))
        db.librarySyncStateDao().put(io.theficos.ereader.data.local.db.LibrarySyncState("B", "hash"))
        assertThat(db.progressDao().ownedBy("B")).isEmpty()
        assertThat(documents.deleteAfterReset(doc, scope, time)).isFalse()
        assertThat(documents.findById(id)).isNotNull()
    }

    @Test fun `acknowledged reset deletion is conditional and never deletes another owners progress`() = runTest {
        db.progressDao().upsert(row("A", 10))
        val doc = requireNotNull(documents.findById(id))
        val (scope, time) = repository.resetForDocument(id, 10)
        assertThat(time).isEqualTo(11)
        assertThat(documents.deleteAfterReset(doc, scope, time)).isFalse()
        db.progressDao().markSyncedIfUnchanged(requireNotNull(db.progressDao().findByDocument(id, "A")))
        db.progressDao().upsert(row("B", 12))
        assertThat(documents.deleteAfterReset(doc, scope, time)).isFalse()
        assertThat(documents.findById(id)).isNotNull()
    }
}
