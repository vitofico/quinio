package io.theficos.ereader.data.local.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AccountProgressMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        EReaderDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test fun `18 to 19 preserves visible guest progress and notes across document replacement`() {
        val name = "account-progress-19.db"
        helper.createDatabase(name, 18).use { db ->
            db.execSQL("INSERT INTO documents (id, contentHash, title, downloadUrl, localPath, downloadedAt) VALUES (1, 'hash', 'Book', '', '', 1)")
            db.execSQL("INSERT INTO progress (id, documentId, locator, percent, updatedAt, localUpdatedAt, syncedAt) VALUES (7, 1, 'kept-position', .5, 10, 11, 0)")
            db.execSQL("INSERT INTO memory_bookmarks VALUES (1, 'reader', 'kept-note-locator', 'Note', 'Passage', 12)")
        }
        helper.runMigrationsAndValidate(name, 19, true, EReaderDatabase.MIGRATION_18_19).use { db ->
            db.query("SELECT ownerScope, locator, localUpdatedAt, syncedAt FROM progress WHERE id=7").use { row ->
                assertThat(row.moveToFirst()).isTrue()
                assertThat(row.getString(0)).isEmpty()
                assertThat(row.getString(1)).isEqualTo("kept-position")
                assertThat(row.getLong(2)).isEqualTo(11L)
                assertThat(row.getLong(3)).isEqualTo(0L)
            }
            // Same physical EPUB can now carry positions belonging to two different accounts.
            db.execSQL("INSERT INTO progress (documentId, ownerScope, locator, percent, updatedAt, localUpdatedAt, syncedAt) VALUES (1, 'reader', 'other', .8, 20, 20, 0)")
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("DELETE FROM documents WHERE id=1")
            db.execSQL("INSERT INTO documents (id, contentHash, title, downloadUrl, localPath, downloadedAt) VALUES (2, 'hash', 'Book', '', '', 2)")
            db.query("SELECT contentHash, accountKey, locator, note FROM memory_bookmarks").use { row ->
                assertThat(row.moveToFirst()).isTrue()
                assertThat(row.getString(0)).isEqualTo("hash")
                assertThat(row.getString(1)).isEqualTo("reader")
                assertThat(row.getString(2)).isEqualTo("kept-note-locator")
                assertThat(row.getString(3)).isEqualTo("Note")
            }
            db.query("PRAGMA foreign_key_check").use { assertThat(it.count).isEqualTo(0) }
        }
    }

    @Test fun `19 to 20 adds local recovery history without marking remote positions as local`() {
        val name = "account-progress-20.db"
        helper.createDatabase(name, 19).use { db ->
            db.execSQL("INSERT INTO documents (id, contentHash, title, downloadUrl, localPath, downloadedAt) VALUES (1, 'hash', 'Book', '', '', 1)")
            db.execSQL("INSERT INTO progress (documentId, ownerScope, locator, percent, updatedAt, localUpdatedAt, syncedAt) VALUES (1, 'A', 'mine', .5, 10, 10, 0), (1, 'B', 'remote', .3, 10, 10, 10)")
        }
        helper.runMigrationsAndValidate(name, 20, true, EReaderDatabase.MIGRATION_19_20).use { db ->
            db.query("SELECT locator, previousLocator, userPosition FROM progress ORDER BY ownerScope").use { rows ->
                assertThat(rows.moveToFirst()).isTrue()
                assertThat(rows.getString(0)).isEqualTo("mine")
                assertThat(rows.isNull(1)).isTrue()
                assertThat(rows.getInt(2)).isEqualTo(1)
                assertThat(rows.moveToNext()).isTrue()
                assertThat(rows.getInt(2)).isEqualTo(0)
            }
        }
    }
}
