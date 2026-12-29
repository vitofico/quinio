package io.theficos.ereader.ui.reader

import android.content.Context
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.ui.library.sha256Hex
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// A legacy identifier can include a private catalog URL. Persist only an opaque key.
internal fun notebookAliasKey(identity: DocumentIdentity) = "identity:" + sha256Hex(Json.encodeToString(identity))

internal class NotebookFoldStore(context: Context, private val ownerScope: String) {
    private val prefs = context.applicationContext.getSharedPreferences("notebook_folds", Context.MODE_PRIVATE)

    // Null means the reader has never folded a book. An empty set explicitly closes even a lone book.
    fun read(): Set<String>? = prefs.getStringSet(ownerScope, null)?.toSet()

    fun save(expanded: Set<String>) {
        prefs.edit().putStringSet(ownerScope, expanded).apply()
    }

    // The passages of an export while its file picker is open: Android may restart this screen meanwhile.
    fun readExport(): Set<String>? = prefs.getStringSet("export:$ownerScope", null)?.toSet()

    fun saveExport(ids: Set<String>?) {
        prefs.edit().putStringSet("export:$ownerScope", ids).apply()
    }
}
