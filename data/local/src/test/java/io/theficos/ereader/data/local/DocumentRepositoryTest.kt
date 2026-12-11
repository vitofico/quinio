package io.theficos.ereader.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.local.db.DocumentEntity
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.data.local.db.ProgressEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DocumentRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: EReaderDatabase
    private lateinit var repo: DocumentRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), EReaderDatabase::class.java
        ).allowMainThreadQueries().build()
        // Open now, on the test thread. Left to a Room worker, the open can deadlock
        // with tearDown's close() when the test ends first.
        db.openHelper.writableDatabase
        repo = DocumentRepository(db.documentDao())
    }

    @After fun tearDown() = db.close()


    @Test fun `delete removes the book's cover file along with its EPUB`() = runTest {
        val booksDir = tmp.newFolder("books")
        val epub = File(booksDir, "a.epub").apply { writeText("a") }
        val cover = File(booksDir, "a.cover").apply { writeText("c") }
        val id = db.documentDao().insert(DocumentEntity(
            metadataId = "m1", contentHash = "h1", title = "t", author = null,
            downloadUrl = "u", localPath = epub.path, coverPath = cover.path, downloadedAt = 0,
        ))

        val otherEpub = File(booksDir, "b.epub").apply { writeText("b") }
        val otherCover = File(booksDir, "b.cover").apply { writeText("c") }
        val otherId = db.documentDao().insert(DocumentEntity(
            metadataId = "m2", contentHash = "h2", title = "Other book", author = null,
            downloadUrl = "u2", localPath = otherEpub.path, coverPath = otherCover.path, downloadedAt = 0,
        ))
        val otherProgress = ProgressEntity(
            id = otherId, documentId = otherId, locator = "kept", percent = 0.5,
            updatedAt = 1, localUpdatedAt = 1, syncedAt = 1,
        )
        db.progressDao().upsert(otherProgress)

        repo.delete(checkNotNull(repo.findById(id)))

        assertThat(db.documentDao().findById(id)).isNull()
        assertThat(epub.exists()).isFalse()
        assertThat(cover.exists()).isFalse()
        assertThat(db.documentDao().findById(otherId)?.title).isEqualTo("Other book")
        assertThat(db.progressDao().findByDocument(otherId)).isEqualTo(otherProgress)
        assertThat(otherEpub.readText()).isEqualTo("b")
        assertThat(otherCover.readText()).isEqualTo("c")
    }


    @Test fun `removal keeps another readers and pending account progress`() = runTest {
        val epub = File(tmp.newFolder("protected"), "book.epub").apply { writeText("book") }
        val id = db.documentDao().insert(DocumentEntity(metadataId = null, contentHash = "protected", title = "Book", author = null,
            downloadUrl = "", localPath = epub.path, coverPath = null, downloadedAt = 0))
        val account = DocumentRepository(db.documentDao(), removalScope = { "A" })
        db.progressDao().upsert(ProgressEntity(documentId = id, ownerScope = "A", locator = "pending", percent = .5,
            updatedAt = 10, localUpdatedAt = 10, syncedAt = 0))
        assertThat(account.delete(requireNotNull(account.findById(id)))).isFalse()
        db.progressDao().markSyncedIfUnchanged(requireNotNull(db.progressDao().findByDocument(id, "A")))
        db.progressDao().upsert(ProgressEntity(documentId = id, ownerScope = "B", locator = "other", percent = .5,
            updatedAt = 10, localUpdatedAt = 10, syncedAt = 0))
        assertThat(account.delete(requireNotNull(account.findById(id)))).isFalse()
        assertThat(epub.readText()).isEqualTo("book")
        assertThat(db.progressDao().dirty("B").single().locator).isEqualTo("other")
    }

    @Test fun `guest can explicitly remove an own offline book without server acknowledgement`() = runTest {
        val epub = File(tmp.newFolder("guest"), "book.epub").apply { writeText("book") }
        val id = db.documentDao().insert(DocumentEntity(metadataId = null, contentHash = "guest", title = "Book", author = null,
            downloadUrl = "", localPath = epub.path, coverPath = null, downloadedAt = 0))
        db.progressDao().upsert(ProgressEntity(documentId = id, locator = "guest", percent = .5,
            updatedAt = 10, localUpdatedAt = 10, syncedAt = 0))
        assertThat(repo.delete(requireNotNull(repo.findById(id)))).isTrue()
        assertThat(epub.exists()).isFalse()
        assertThat(db.progressDao().findByDocument(id)).isNull()
    }

}
