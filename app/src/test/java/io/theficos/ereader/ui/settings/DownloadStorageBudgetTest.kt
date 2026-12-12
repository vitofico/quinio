package io.theficos.ereader.ui.settings

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.local.db.DocumentEntity
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.data.local.db.LibrarySyncState
import io.theficos.ereader.data.local.db.ProgressEntity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class DownloadStorageBudgetTest {
    private lateinit var db: EReaderDatabase
    private lateinit var folder: File
    private var account: StorageOwner? = StorageOwner("A", "memory-A", mapOf("catalog" to "Saved catalog"))
    private var active = emptySet<Long>()
    private lateinit var storage: DownloadStorageBudget
    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), EReaderDatabase::class.java)
            .allowMainThreadQueries().build().also { it.openHelper.writableDatabase }
        folder = File.createTempFile("storage-budget", "").apply { delete(); mkdirs() }
        storage = DownloadStorageBudget(db, folder, { account }, { active })
    }
    @After fun cleanup() { db.close(); folder.deleteRecursively() }
    private suspend fun seed(hash: String, bytes: Int, time: Long, scope: String = "A", synced: Boolean = true): Long {
        val file = File(folder, "$hash.epub").apply { writeBytes(ByteArray(bytes)) }
        val id = db.documentDao().insert(DocumentEntity(metadataId = null, contentHash = hash, title = hash, author = null,
            downloadUrl = "https://catalog.example/book/$hash", localPath = file.absolutePath, coverPath = null,
            downloadedAt = time, catalogId = "catalog"))
        db.progressDao().upsert(ProgressEntity(documentId = id, ownerScope = scope, locator = "location", percent = 1.0,
            updatedAt = time, localUpdatedAt = time, syncedAt = if (synced) time else 0, finishedAt = time))
        db.librarySyncStateDao().put(LibrarySyncState(scope, hash))
        return id
    }

    @Test fun `target selects old recoverable bytes and reclaim retains every reading row`() = runBlocking {
        val old = seed("old", 40, 10)
        val newer = seed("newer", 60, 20)
        val pending = seed("pending", 100, 30, synced = false)
        val other = seed("other", 100, 40, scope = "B")
        val open = seed("open", 100, 50)
        active = setOf(open)
        val preview = storage.preview()
        assertThat(preview.suggest(50)).containsExactly(old, newer)
        assertThat(preview.books.first { it.id == pending }.protection).isEqualTo(StorageProtection.PENDING)
        assertThat(preview.books.first { it.id == other }.protection).isEqualTo(StorageProtection.OTHER_READER)
        assertThat(preview.books.first { it.id == open }.protection).isEqualTo(StorageProtection.ACTIVE)
        assertThat(storage.reclaim(preview, setOf(old, pending, other, open))).isEqualTo(StorageReclaimed(40, 1))
        assertThat(File(folder, "old.epub").exists()).isFalse()
        assertThat(File(folder, "other.epub").exists()).isTrue()
        assertThat(db.documentDao().findById(old)).isNotNull()
        assertThat(db.progressDao().findByDocument(old, "A")?.locator).isEqualTo("location")
    }

    @Test fun `new pending edit after preview protects the file at confirmation`() = runBlocking {
        val id = seed("book", 40, 10)
        val preview = storage.preview()
        val original = requireNotNull(db.progressDao().findByDocument(id, "A"))
        db.progressDao().saveLocal(original.copy(updatedAt = 20))
        assertThat(storage.reclaim(preview, setOf(id))).isEqualTo(StorageReclaimed(0, 0))
        assertThat(File(folder, "book.epub").exists()).isTrue()
    }

    @Test(expected = IllegalStateException::class) fun `account switch invalidates an existing cleanup preview`() = runBlocking {
        val id = seed("book", 40, 10)
        val preview = storage.preview()
        account = StorageOwner("B", "memory-B", emptyMap())
        storage.reclaim(preview, setOf(id))
        Unit
    }

    @Test fun `fifty thousand synced annotations leave only distinct pending hashes including new deletions`() = runBlocking {
        val id = seed("book", 40, 10)
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("""
            WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i < 50000)
            INSERT INTO highlights (id, ownerScope, contentHash, locator, text, colour, bookTitle, createdAt, updatedAt, syncedAt)
            SELECT 'note-' || i, 'A', 'book', 'here', 'text', 'PINK', 'Book', 1, 2, 2 FROM n
        """.trimIndent())
        val preview = storage.preview()
        assertThat(preview.suggest(40)).containsExactly(id)
        sqlite.execSQL("""
            INSERT INTO highlights (id, ownerScope, contentHash, locator, text, colour, bookTitle, createdAt, updatedAt, syncedAt, deletedAt)
            VALUES ('one','A','book','here','text','PINK','Book',1,3,2,3),
                   ('two','A','second','here','text','PINK','Book',1,3,NULL,NULL),
                   ('three','A','third','here','text','PINK','Book',1,3,1,NULL),
                   ('four','A','third','here','text','PINK','Book',1,3,1,NULL)
        """.trimIndent())
        assertThat(db.highlightSyncDao().pendingHashes("A")).containsExactly("book", "second", "third")
        assertThat(storage.reclaim(preview, setOf(id))).isEqualTo(StorageReclaimed(0, 0))
        assertThat(File(folder, "book.epub").isFile).isTrue()
    }
}
