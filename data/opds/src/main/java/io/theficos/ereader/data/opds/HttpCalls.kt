package io.theficos.ereader.data.opds

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Response

/**
 * Runs the request and [read]s its answer on the calling thread. Cancelling the coroutine aborts the connection,
 * also while the first byte is awaited or the body is being read.
 */
internal suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    continuation.resumeWith(runCatching { execute().use(read) })
}
