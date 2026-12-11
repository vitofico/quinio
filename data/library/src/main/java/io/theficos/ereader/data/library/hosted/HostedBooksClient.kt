package io.theficos.ereader.data.library.hosted

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

@Serializable
data class HostedBook(
    val id: String,
    @SerialName("content_hash") val contentHash: String,
    @SerialName("identity_hash_version") val identityHashVersion: Int = 1,
    val bytes: Long,
    val sha256: String,
    val state: String,
    val title: String? = null,
)

@Serializable
data class HostedBooksPage(
    val books: List<HostedBook>,
    @SerialName("next_cursor") val nextCursor: String? = null,
)

@Serializable
data class HostedBooksCapabilities(
    @SerialName("max_file_bytes") val maxFileBytes: Long,
    @SerialName("allowance_bytes") val allowanceBytes: Long,
    @SerialName("used_bytes") val usedBytes: Long,
)

/** Bind URL and authenticated HTTP to one account for this screen's lifetime. */
class HostedBooksClient(private val baseUrl: String, private val http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }
    private fun url(vararg parts: String) = baseUrl.trimEnd('/').toHttpUrl().newBuilder()
        .addPathSegments("books/v1").apply { parts.forEach { addPathSegment(it) } }.build()

    suspend fun capabilities(): HostedBooksCapabilities = read(Request.Builder().url(url("capabilities")).build())

    suspend fun page(cursor: String? = null): HostedBooksPage {
        val url = url("books").newBuilder().addQueryParameter("limit", "100")
        cursor?.let { url.addQueryParameter("cursor", it) }
        return read(Request.Builder().url(url.build()).build())
    }

    private suspend inline fun <reified T> read(request: Request): T =
        http.newCall(request).await().use { response ->
            if (!response.isSuccessful) throw HostedBooksException(response.code)
            withContext(Dispatchers.IO) { json.decodeFromString<T>(response.body?.string().orEmpty()) }
        }

    /** The caller owns a private temporary file and removes it on every exit. */
    suspend fun download(book: HostedBook, target: File) {
        require(book.bytes in 1..128L * 1024 * 1024) { "Book exceeds this reader's file limit" }
        require(Regex("[0-9a-f]{64}").matches(book.sha256)) { "Invalid book checksum" }
        http.newCall(Request.Builder().url(url("books", book.id, "content")).build()).await().use { response ->
            if (!response.isSuccessful) throw HostedBooksException(response.code)
            withContext(Dispatchers.IO) {
                val digest = MessageDigest.getInstance("SHA-256")
                var bytes = 0L
                val body = response.body ?: throw IOException("Empty book response")
                body.byteStream().use { input -> target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        bytes += count
                        if (bytes > book.bytes) throw IOException("Book size mismatch")
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                } }
                val checksum = digest.digest().joinToString("") { "%02x".format(it) }
                if (bytes != book.bytes || checksum != book.sha256) throw IOException("Book checksum mismatch")
            }
        }
    }
}

class HostedBooksException(val status: Int) : IOException("Hosted books request failed: $status")

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!continuation.isCancelled) continuation.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, undelivered, _ -> undelivered.close() }
        }
    })
}
