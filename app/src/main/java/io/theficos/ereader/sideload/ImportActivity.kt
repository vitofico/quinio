package io.theficos.ereader.sideload

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import io.theficos.ereader.EReaderApp
import io.theficos.ereader.ui.UiText
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import kotlinx.coroutines.launch

/**
 * Transient sink activity for share-sheet (`ACTION_SEND`, or
 * `ACTION_SEND_MULTIPLE` for several books at once) and file-manager
 * (`ACTION_VIEW`) intents pointed at the app. Stays alive only as long as
 * needed to copy the content URI bytes into app-private storage — content
 * URI grants are tied to this activity's lifecycle, so we MUST NOT hand the
 * URI to a background WorkManager job and finish() early.
 *
 * Manifest config: `taskAffinity=""` + `excludeFromRecents="true"` keeps the
 * import flow out of the user's MainActivity task stack and out of recents,
 * so a user who shared a book from another app doesn't end up with Quinio
 * sitting in their multitasker switcher.
 *
 * UI: deliberately minimal — a toast on completion. Spec forbids any
 * curation / metadata-confirm UI in v1.
 */
class ImportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = extractImportUris(intent)
        if (uris.isEmpty()) {
            Toast.makeText(this, getString(R.string.sideload_couldn_t_read_the_shared_file), Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val container = (application as EReaderApp).container
        val queue = container.queues.store(container.highlightRepository.ownerScope)
        val importer = container.sideloadImporter
        lifecycleScope.launch {
            val message = importer.importShared(uris) { result ->
                queue.owner == container.highlightRepository.ownerScope && importer.matchQueue(result, queue)
            }
            Toast.makeText(this@ImportActivity, message.asString(this@ImportActivity), Toast.LENGTH_LONG).show()
            finish()
        }
    }
}

/** Imports the shared files one after another. Returns the one message that tells how it went. */
internal suspend fun SideloadImporter.importShared(
    uris: List<Uri>,
    matchQueue: suspend (SideloadResult) -> Boolean,
): UiText {
    val results = uris.map { uri -> import(uri).let { it to matchQueue(it) } }
    val (result, matched) = results.singleOrNull() ?: return uiText(
        R.string.sideload_several_done,
        results.count { it.first is SideloadResult.Imported },
        results.count { it.first is SideloadResult.AlreadyImported },
        results.count { it.first is SideloadResult.Failed },
    )
    return if (matched) uiText(R.string.queue_import_matched) else when (result) {
        is SideloadResult.Imported -> uiText(R.string.common_imported, result.title)
        is SideloadResult.AlreadyImported -> uiText(result.messageRes, result.title)
        is SideloadResult.Failed -> uiText(result.reason.messageRes)
    }
}
