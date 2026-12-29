package io.theficos.ereader.data.library.hosted

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Explicit download/import only. There is deliberately no upload or remote-delete API. */
class HostedBooksRepository(
    val client: HostedBooksClient,
    private val temporaryDirectory: File,
    private val isCurrentAccount: () -> Boolean,
    private val findByContentHash: suspend (String) -> Long?,
    /** False for a book this device lists but whose file is gone. */
    private val hasFile: suspend (Long) -> Boolean,
    private val contentHash: (File) -> String,
    private val importEpub: suspend (File) -> Long,
    private val restoreProgress: suspend (String) -> Unit,
) {
    private val mutex = Mutex()
    private fun checkAccount() { check(isCurrentAccount()) { "Account changed. Reopen hosted books." } }

    suspend fun keep(book: HostedBook): Long = mutex.withLock {
        withContext(Dispatchers.IO) {
            checkAccount()
            require(book.state == "ready" && book.identityHashVersion == 1) { "Unsupported hosted book" }
            findByContentHash(book.contentHash)?.takeIf { hasFile(it) }?.let {
                checkAccount()
                restoreProgress(book.contentHash)
                return@withContext it
            }
            temporaryDirectory.mkdirs()
            val file = File.createTempFile("hosted-", ".epub", temporaryDirectory)
            try {
                client.download(book, file)
                checkAccount()
                check(contentHash(file) == book.contentHash) { "Book edition mismatch" }
                val id = findByContentHash(book.contentHash)?.takeIf { hasFile(it) } ?: importEpub(file)
                checkAccount()
                check(findByContentHash(book.contentHash) == id) { "Imported edition mismatch" }
                // Restore must use this account's captured session and a full progress pull;
                // a delta cursor may already have passed this newly downloaded document.
                restoreProgress(book.contentHash)
                id
            } finally { file.delete() }
        }
    }
}
