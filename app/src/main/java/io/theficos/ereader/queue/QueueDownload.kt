package io.theficos.ereader.queue

import io.theficos.ereader.auth.CalibreCredentialStore
import io.theficos.ereader.auth.CatalogSession
import io.theficos.ereader.core.identity.extractIdentity
import io.theficos.ereader.core.metadata.EpubProtection
import io.theficos.ereader.core.metadata.classifyEpubProtection
import io.theficos.ereader.core.metadata.readOpfBundle
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.data.ai.AiRepository
import io.theficos.ereader.data.ai.CatalogInsightStash
import io.theficos.ereader.data.ai.InsightSyncRepository
import io.theficos.ereader.data.library.LibraryUploader
import io.theficos.ereader.data.local.DocumentRepository
import io.theficos.ereader.data.local.db.DocumentDao
import io.theficos.ereader.data.local.db.SyncStateDao
import io.theficos.ereader.data.opds.BookDownloader
import io.theficos.ereader.data.opds.OpdsHttpClient
import io.theficos.ereader.data.sync.SyncEnqueuer
import io.theficos.ereader.di.AppContainer
import io.theficos.ereader.di.catalogInsightScope
import io.theficos.ereader.di.quireServerUrlOrNull
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class InvalidDownloadedEpub(val protectedEpub: Boolean = false) : IOException()
internal class QueueCatalogChanged : IOException()

internal suspend fun downloadQueue(
    container: AppContainer,
    item: QueueItem,
    onProgress: (Long, Long) -> Unit,
    requested: () -> Boolean,
): Document = QueueDownload(
    container.credentialStore, container.opdsHttp, container.booksDir,
    container.documentRepository, container.queueDocumentDao, container.syncStateDao,
    { SyncEnqueuer.enqueue(container.appContext, expedited = true, replaceExisting = true) },
    container.libraryUploader, container.catalogInsightStash, container.aiRepository, container.insightSyncRepository,
).fetch(item, requested, onProgress)

/** Download a selected edition without borrowing the login of the catalog now on screen. */
internal class QueueDownload(
    private val credentials: CalibreCredentialStore,
    private val http: OpdsHttpClient,
    private val booksDir: File,
    private val docs: DocumentRepository,
    private val dao: DocumentDao,
    private val syncState: SyncStateDao,
    private val enqueueSync: () -> Unit,
    private val uploader: LibraryUploader? = null,
    private val stash: CatalogInsightStash? = null,
    private val ai: AiRepository? = null,
    private val insights: InsightSyncRepository? = null,
) {
    suspend fun fetch(
        item: QueueItem,
        requested: () -> Boolean = { true },
        onProgress: (Long, Long) -> Unit,
    ): Document = withContext(Dispatchers.IO) {
        val edition = requireNotNull(item.edition)
        val account = credentials.getAccount()
        fun selected() = credentials.catalogs.value.firstOrNull {
            it.id == edition.catalogId && queueCatalogKey(it) == edition.catalogKey
        }?.catalog
        val catalog = selected() ?: throw QueueCatalogChanged()
        fun current() = credentials.getAccount() == account && selected() == catalog
        fun verify() {
            if (!requested()) throw CancellationException("Queue request changed")
            if (!current()) throw QueueCatalogChanged()
        }
        val session = CatalogSession(listOf(catalog), catalog, account)
        val downloader = BookDownloader(http.catalogHttpFor(session), booksDir)
        val existing = docs.findByDownloadUrl(edition.url)
        verify()
        if (existing != null && File(existing.localPath).isFile) return@withContext existing

        val name = queueTransferName(item.id)
        val document = try {
            val file = downloader.downloadResumable(edition.url, name, onProgress)
            currentCoroutineContext().ensureActive()
            verify()
            when (classifyEpubProtection(file)) {
                EpubProtection.PROTECTED -> throw InvalidDownloadedEpub(protectedEpub = true)
                EpubProtection.UNREADABLE -> throw InvalidDownloadedEpub()
                EpubProtection.NO_MARKERS -> Unit
            }
            val identity = extractIdentity(file)
            val duplicate = docs.findByIdentity(identity)
            if (duplicate != null && duplicate.identity.contentHash != identity.contentHash) {
                // A reused metadata id must never replace a different book's offline copy.
                throw InvalidDownloadedEpub()
            }
            if (duplicate != null && File(duplicate.localPath).isFile) {
                duplicate
            } else {
                val opf = readOpfBundle(file, fallbackTitle = edition.title)
                val stem = UUID.randomUUID().toString()
                val target = File(booksDir, "$stem.epub")
                val cover = if (duplicate == null && edition.coverUrl != null) {
                    verify()
                    downloader.downloadCover(edition.coverUrl, "$stem.cover")
                } else null
                var stored = false
                try {
                    currentCoroutineContext().ensureActive()
                    // Finish the local handoff once it starts. A worker stopped during the Room
                    // write must not remove the file just committed to the library.
                    val id = withContext(NonCancellable) {
                        verify()
                        if (!file.renameTo(target)) throw IOException("Could not save EPUB")
                        val id = if (duplicate != null) {
                            if (dao.attachDownload(duplicate.id, duplicate.localPath, target.path) != 1) {
                                throw IOException("Library changed during download")
                            }
                            duplicate.id
                        } else {
                            docs.insert(
                                identity = identity, title = edition.title, author = edition.author,
                                downloadUrl = edition.url, localPath = target.path, coverPath = cover?.path,
                                downloadedAt = System.currentTimeMillis(), seriesName = opf.seriesName,
                                seriesIndex = opf.seriesPosition?.toDouble(), catalogId = edition.catalogId,
                            )
                        }
                        stored = true
                        id
                    }
                    docs.findById(id) ?: throw IOException("Book removed during download")
                } finally {
                    if (!stored) {
                        target.delete()
                        cover?.delete()
                    }
                }
            }
        } finally {
            File(booksDir, name).delete()
        }

        if (account?.quireServerUrlOrNull() != null && current() && requested()) {
            // The mirror must finish before promotion checks ownership. A failed hook
            // cannot turn a successfully imported book into a failed download.
            bestEffort { uploader?.enqueueOne(document.id)?.join() }
            val scope = account.catalogInsightScope(catalog)
            if (scope != null && current() && requested()) bestEffort {
                val entry = stash?.peek(scope, edition.url) ?: return@bestEffort
                if (ai?.promoteInsight(entry.catalogIdentity, document.identity, entry.tone, entry.language) == true) {
                    stash.remove(scope, edition.url)
                    if (current()) insights?.requestSync("after_promote")
                }
            }
            // Pull progress which might have arrived before this document existed.
            if (current() && requested()) bestEffort { syncState.clearAll() }
            if (current() && requested()) bestEffort { enqueueSync() }
        }
        document
    }

    private suspend fun bestEffort(block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Normal account sync retries independently. Never log acquisition URLs.
        }
    }
}
