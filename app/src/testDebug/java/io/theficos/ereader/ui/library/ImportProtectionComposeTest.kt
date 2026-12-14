package io.theficos.ereader.ui.library

import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.library.LibraryUploader
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.QueueStatus
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.sideload.SideloadImporter
import io.theficos.ereader.sideload.writeTestEpub
import io.theficos.quire.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class, qualifiers = "en")
class ImportProtectionComposeTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    @Test fun protectedImportWarnsWithoutReplacingQueueEntry() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val store = QueueStore(ctx, "protected-import")
        store.add(QueueItem("Requested book", status = QueueStatus.UNAVAILABLE))
        val before = store.state.value
        val file = writeTestEpub(tmp.newFile("protected.epub"), "book", "Requested book", withLicense = true)
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
                ) {
                    dispatchResult(requestCode, Uri.fromFile(file))
                }
            }
        }
        val scope = CoroutineScope(Dispatchers.IO)
        val db = Room.inMemoryDatabaseBuilder(ctx, EReaderDatabase::class.java).build()
        try {
            val importer = SideloadImporter(
                DocumentRepository(db.documentDao()), LibraryUploader(scope) { error("No upload expected") },
                tmp.newFolder("books"), ctx.contentResolver, scope,
            )
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    ReadingPlanScreen(
                        owner = store.owner, books = emptyList(), locator = { null }, queueStore = store,
                        sideloadImporter = importer, onSearchCatalog = {}, onInsights = {}, onOpen = {},
                        onBack = {}, onSourceBook = {},
                    )
                }
            }
            compose.onNodeWithContentDescription(ctx.getString(R.string.library_more_book, "Requested book")).performScrollTo().performClick()
            compose.onNodeWithText(ctx.getString(R.string.common_import_epub)).performClick()
            val warning = ctx.getString(R.string.import_protected_epub)
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(warning).fetchSemanticsNodes().isNotEmpty()
            }
            assertThat(store.state.value).isEqualTo(before)
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
