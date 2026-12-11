package io.theficos.ereader.data.library

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException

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

    // Import has already committed the book. An unavailable mirror must not
    // crash this standalone job. The next scheduled pass retries pending rows.
    fun enqueueOne(@Suppress("UNUSED_PARAMETER") documentId: Long): Job = scope.launch {
        try {
            runOnce()
        } catch (_: IOException) {
            return@launch
        } catch (_: LibraryHttpException) {
            return@launch
        } catch (_: SerializationException) {
            return@launch
        }
    }
}

data class UploadResult(val attempted: Int, val succeeded: Int, val abortedOnAuth: Boolean)

/** Calibre often joins authors with ampersands or commas. */
internal fun parseAuthors(raw: String?): List<String> = raw.orEmpty().split(',', '&').map { it.trim() }.filter { it.isNotEmpty() }
