package io.theficos.ereader.sideload

import android.content.ContentResolver
import android.content.SharedPreferences
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.queue.QueueStatus
import io.theficos.ereader.core.identity.extractIdentity
import io.theficos.ereader.core.metadata.EpubProtection
import io.theficos.ereader.core.metadata.classifyEpubProtection
import io.theficos.ereader.core.metadata.readOpfBundle
import io.theficos.ereader.core.model.CURRENT_IDENTITY_HASH_VERSION
import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.core.model.SIDELOAD_URL_PREFIX
import io.theficos.ereader.data.library.LibraryUploader
import io.theficos.ereader.data.local.DocumentRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Phase-0 / A-3: ingest path for sideloaded EPUBs (share-sheet + `+ Import`).
 *
 * The pipeline is intentionally minimal per spec ("no curation /
 * library-management flourishes in v1"):
 *   1. Stream-copy the [Uri] into [booksDir] under a UUID filename so
 *      everything downstream operates on a real seekable [File] (required by
 *      [extractIdentity] / [contentHash], which use [java.io.RandomAccessFile]).
 *   2. Validate the bytes are an EPUB container (META-INF/container.xml +
 *      rootfile OPF present) before touching Room. Without this gate, any zip
 *      or even arbitrary file would get hashed and inserted.
 *   3. Compute the identity hash via [extractIdentity] — DO NOT inline copy
 *      that logic; spec/F-2 contract demand the shared module is the only
 *      source of truth.
 *   4. Dedup against existing rows by identity (uses the same `findByIdentity`
 *      the catalog path uses) and as a last line of defense catch the
 *      `SQLiteConstraintException` from the unique index on `contentHash`
 *      (the schema-level uniqueness is the actual correctness boundary).
 *   5. Stamp [CURRENT_IDENTITY_HASH_VERSION] on insert — F-2 wiring.
 *   6. Store the EPUB's own cover image as `<uuid>.cover` beside the book,
 *      exactly where the catalog download path puts the cover it fetches
 *      ([EpubCoverWriter]). A cover failure only costs the cover, never
 *      the import.
 *
 * Failures clean up the staged `.part` file and any renamed `.epub` file we
 * created but failed to commit, so process-death recovery only has to sweep
 * leaked `.part` artifacts ([sweepStaleParts]).
 */
class SideloadImporter(
    private val documentRepository: DocumentRepository,
    private val libraryUploader: LibraryUploader,
    private val booksDir: File,
    private val contentResolver: ContentResolver,
    private val uploaderScope: CoroutineScope,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /**
     * Best-effort hook fired ONLY after a successful (non-duplicate) import,
     * to mirror the catalog download path's `SyncEnqueuer.enqueue(...)`
     * parity step. A returning user may have server-side progress for the
     * newly sideloaded book's identity that an earlier pull silently dropped
     * (no local doc to attach to); a sync after a new document pulls progress
     * from the start and attaches it. AppContainer wires this up; tests can
     * leave it as the default no-op.
     */
    private val onSuccessfulImport: suspend () -> Unit = {},
    private val usableSpace: () -> Long = { booksDir.usableSpace },
) {
    /**
     * Serializes concurrent imports against each other. The schema-level
     * unique index on `contentHash` is the correctness boundary, but this
     * mutex avoids two parallel imports both copying + hashing the same
     * 200MB EPUB just to have the second one rejected. Strictly an
     * optimization / UX nicety.
     */
    private val importMutex = Mutex()

    init { booksDir.mkdirs() }

    suspend fun import(uri: Uri, displayNameHint: String? = null): SideloadResult =
        importMutex.withLock { importLocked(uri, displayNameHint) }

    // Only reader-initiated imports participate. Server restores and conversions bypass this hook.
    internal suspend fun matchQueue(
        result: SideloadResult, queue: QueueStore, target: String? = null,
    ): Boolean {
        if (queue.state.value.items.none { it.status == QueueStatus.AWAITING_IMPORT }) return false
        val id = when (result) {
            is SideloadResult.Imported -> result.documentId
            is SideloadResult.AlreadyImported -> result.documentId
            is SideloadResult.Failed -> return false
        }
        return try {
            withContext(Dispatchers.IO) {
                val book = documentRepository.findById(id) ?: return@withContext false
                val file = File(book.localPath)
                if (!file.isFile) return@withContext false
                queue.matchImport(book, readOpfBundle(file, fallbackTitle = ""), target)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // A metadata or queue failure must not invalidate an already completed import.
            false
        }
    }

    private suspend fun importLocked(uri: Uri, displayNameHint: String?): SideloadResult =
        withContext(Dispatchers.IO) {
            // A file:// caller may pass a book title as its hint, not the actual filename.
            val external = uri.scheme == ContentResolver.SCHEME_CONTENT
            val name = if (external) displayNameHint ?: queryDisplayName(contentResolver, uri) else null
            val mime = if (external) runCatching { contentResolver.getType(uri) }.getOrNull() else null
            unsupportedBookFormat(name ?: uri.lastPathSegment, mime)?.let {
                return@withContext SideloadResult.Failed(it)
            }
            val baseName = UUID.randomUUID().toString()
            val partFile = File(booksDir, "$baseName.epub.part")
            val finalFile = File(booksDir, "$baseName.epub")
            val coverFile = File(booksDir, "$baseName.cover")
            // Whatever goes wrong, no file stays behind that no book points to.
            var stored = false
            val imported = try {
                copyInto(partFile, uri)?.let { return@withContext SideloadResult.Failed(it) }

                val rejection = when (classifyEpubProtection(partFile)) {
                    EpubProtection.NO_MARKERS -> null
                    EpubProtection.PROTECTED -> SideloadFailure.ProtectedEpub
                    EpubProtection.UNREADABLE -> SideloadFailure.InvalidEpub
                }
                if (rejection != null) return@withContext SideloadResult.Failed(rejection)

                if (!partFile.renameTo(finalFile)) return@withContext SideloadResult.Failed(storageFailure())

                val identity = try {
                    extractIdentity(finalFile)
                } catch (t: Throwable) {
                    Log.w(TAG, "extractIdentity threw for $finalFile", t)
                    return@withContext SideloadResult.Failed(SideloadFailure.InvalidEpub)
                }
                if (identity.contentHash.isNullOrBlank()) {
                    return@withContext SideloadResult.Failed(SideloadFailure.InvalidEpub)
                }

                documentRepository.findByIdentity(identity)?.let { existing ->
                    // The same book whose file is gone from this device gets this copy.
                    val fileLost = existing.identity.contentHash == identity.contentHash &&
                        !File(existing.localPath).isFile
                    if (fileLost) withContext(NonCancellable) {
                        stored = documentRepository.attachDownload(existing, finalFile.absolutePath)
                    }
                    return@withContext SideloadResult.AlreadyImported(existing.id, existing.title, restored = stored)
                }

                val bundle = readOpfBundle(finalFile, fallbackTitle = (displayNameHint ?: name)?.takeIf { it.isNotBlank() }
                    ?: finalFile.nameWithoutExtension)
                val cover = writeCoverOrNull(finalFile, coverFile)

                try {
                    // A row that made it in must keep its file, even when the import is cancelled here.
                    withContext(NonCancellable) {
                        val id = documentRepository.insert(
                            identity = DocumentIdentity(
                                metadataId = identity.metadataId,
                                contentHash = identity.contentHash,
                                identityHashVersion = CURRENT_IDENTITY_HASH_VERSION,
                            ),
                            title = bundle.title,
                            author = bundle.author,
                            // Sideloaded books have no source URL. Use a synthetic
                            // `sideload://` URI keyed by content hash so the NOT NULL
                            // `downloadUrl` column stays satisfied and the value is
                            // distinguishable from real OPDS hrefs. Stable across
                            // re-imports of the same bytes — useful if we ever want
                            // a "this is a sideload" filter without a schema column.
                            downloadUrl = "${SIDELOAD_URL_PREFIX}v1/${identity.contentHash}",
                            localPath = finalFile.absolutePath,
                            coverPath = cover?.absolutePath,
                            downloadedAt = nowMillis(),
                            seriesName = bundle.seriesName,
                            seriesIndex = bundle.seriesIndex,
                            identityHashVersion = CURRENT_IDENTITY_HASH_VERSION,
                        )
                        stored = true
                        SideloadResult.Imported(id, bundle.title)
                    }
                } catch (e: SQLiteConstraintException) {
                    // Race: a parallel import won the insert. Treat as duplicate.
                    Log.d(TAG, "constraint hit on sideload insert (race against parallel import)", e)
                    val existing = documentRepository.findByIdentity(identity)
                    return@withContext if (existing != null) {
                        SideloadResult.AlreadyImported(existing.id, existing.title)
                    } else {
                        SideloadResult.Failed(SideloadFailure.IoError)
                    }
                } catch (e: SQLiteException) {
                    Log.w(TAG, "sideload insert failed", e)
                    return@withContext SideloadResult.Failed(storageFailure())
                }
            } finally {
                if (!stored) listOf(partFile, finalFile, coverFile).forEach { it.delete() }
            }

            // Fire-and-forget library upload so the server learns about the
            // new identity. Mirrors the catalog path; failures are logged
            // inside the uploader and the next app-start backfill retries.
            uploaderScope.launch {
                runCatching { libraryUploader.enqueueOne(imported.documentId).join() }
                    .onFailure { Log.w(TAG, "enqueueOne failed for sideload id=${imported.documentId}", it) }
            }

            runCatching { onSuccessfulImport() }
                .onFailure { Log.w(TAG, "onSuccessfulImport hook failed", it) }

            imported
        }

    /** Copies [uri] to [dest]. Null when it worked; a file that can't be read is told apart from one that can't be stored. */
    private fun copyInto(dest: File, uri: Uri): SideloadFailure? {
        var storing = false
        return try {
            val source = contentResolver.openInputStream(uri) ?: return SideloadFailure.UriUnreadable
            source.use { input ->
                storing = true
                dest.outputStream().use { out ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        storing = false
                        val read = input.read(buffer)
                        storing = true
                        if (read < 0) break
                        out.write(buffer, 0, read)
                    }
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "copy failed for $uri", e)
            if (storing) storageFailure() else SideloadFailure.UriUnreadable
        }
    }

    private fun storageFailure(): SideloadFailure =
        if (usableSpace() < MIN_FREE_BYTES) SideloadFailure.NoSpace else SideloadFailure.IoError

    /**
     * Removes any leaked `*.epub.part` and `*.cover.part` files in [booksDir].
     * Called at app startup so process death mid-import doesn't leak storage.
     * Best-effort; failures are silent (the next sweep will retry).
     */
    suspend fun sweepStaleParts() = withContext(Dispatchers.IO) {
        runCatching {
            booksDir.listFiles { f -> f.isFile && (f.name.endsWith(".epub.part") || f.name.endsWith(".cover.part")) }
                ?.forEach { it.delete() }
        }
    }

    /**
     * Gives books imported before covers were extracted their cover, from the
     * EPUB already on disk. Runs once per install: [prefs] remembers that the
     * pass finished, so books that have no cover are not reopened on every
     * start. Only sideloaded rows without a cover are touched; catalog books
     * keep whatever their download stored. Returns how many covers it added.
     */
    suspend fun backfillCoversOnce(prefs: SharedPreferences): Int = importMutex.withLock {
        withContext(Dispatchers.IO) {
            if (prefs.getBoolean(KEY_COVER_BACKFILL_DONE, false)) return@withContext 0
            val candidates = documentRepository.observeLibrary().first()
                .filter { it.coverPath == null && it.downloadUrl.startsWith(SIDELOAD_URL_PREFIX) }
            var added = 0
            for (doc in candidates) {
                val epub = File(doc.localPath)
                if (!epub.isFile) continue
                val cover = writeCoverOrNull(epub, File(booksDir, "${epub.nameWithoutExtension}.cover")) ?: continue
                if (documentRepository.setCoverPathIfMissing(doc.id, cover.absolutePath)) added++ else cover.delete()
            }
            prefs.edit().putBoolean(KEY_COVER_BACKFILL_DONE, true).apply()
            Log.i(TAG, "cover backfill: ${candidates.size} sideloaded books without a cover, $added covers added")
            added
        }
    }

    /** [EpubCoverWriter.write], except that a failure is logged and yields no cover. */
    private fun writeCoverOrNull(epub: File, dest: File): File? = try {
        EpubCoverWriter.write(epub, dest)
    } catch (t: Throwable) {
        Log.w(TAG, "cover extraction failed for ${epub.name}; keeping the book without a cover", t)
        dest.delete()
        null
    }

    companion object {
        private const val TAG = "SideloadImporter"
        /** Less free storage than this explains a failed write. */
        private const val MIN_FREE_BYTES = 1L shl 20
        private const val KEY_COVER_BACKFILL_DONE = "sideload.cover_backfill_done"

        /**
         * Best-effort lookup of a human-readable display name for a content URI,
         * used as the fallback EPUB title when OPF metadata is missing.
         */
        fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        } catch (t: Throwable) {
            Log.w(TAG, "queryDisplayName failed for $uri", t)
            null
        }
    }
}

sealed interface SideloadResult {
    data class Imported(val documentId: Long, val title: String) : SideloadResult
    /** [restored]: the book had lost its file on this device and now has this copy. */
    data class AlreadyImported(val documentId: Long, val title: String, val restored: Boolean = false) : SideloadResult
    data class Failed(val reason: SideloadFailure) : SideloadResult
}

enum class SideloadFailure {
    /** The content URI couldn't be opened or read at all. */
    UriUnreadable,
    /** The file isn't a structurally valid EPUB (no container, no OPF, etc.). */
    InvalidEpub,
    ProtectedEpub,
    LicenseFile,
    KindleFormat,
    /** The device has no storage left for the book. */
    NoSpace,
    /** Another local I/O failure, such as a failed rename. */
    IoError,
}
