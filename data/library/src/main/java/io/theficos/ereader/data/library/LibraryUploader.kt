package io.theficos.ereader.data.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Foreground/import entry point for the same account-bound mirror policy used by WorkManager. */
class LibraryUploader(
    private val scope: CoroutineScope,
    private val upload: suspend () -> UploadResult,
) {
    suspend fun runOnce(): UploadResult = try {
        upload()
    } catch (error: LibraryHttpException) {
        if (error.code != 401) throw error
        UploadResult(attempted = 1, succeeded = 0, abortedOnAuth = true)
    }

    fun enqueueOne(@Suppress("UNUSED_PARAMETER") documentId: Long): Job = scope.launch { runOnce() }
}

data class UploadResult(val attempted: Int, val succeeded: Int, val abortedOnAuth: Boolean)

/** Calibre often joins authors with ampersands or commas. */
internal fun parseAuthors(raw: String?): List<String> = raw.orEmpty().split(',', '&').map { it.trim() }.filter { it.isNotEmpty() }
