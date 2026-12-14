package io.theficos.ereader.data.opds

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

class BookDownloadException(val statusCode: Int) : IOException("Book download failed (HTTP $statusCode)")

class BookDownloader(
    private val okHttp: OkHttpClient,
    private val booksDir: File,
) {
    init { booksDir.mkdirs() }

    suspend fun download(
        url: String,
        destFileName: String,
        onProgress: (bytesSent: Long, total: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val response = openDownload(url)
        response.use {
            check(it.isSuccessful) { "Download failed ${it.code} for ${redactUrl(url)}" }
            val total = it.body!!.contentLength()
            val out = File(booksDir, destFileName)
            val tmp = File(booksDir, "$destFileName.part")
            try {
                it.body!!.byteStream().use { input ->
                    tmp.outputStream().use { sink ->
                        val buffer = ByteArray(64 * 1024)
                        var sent = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n <= 0) break
                            sink.write(buffer, 0, n)
                            sent += n
                            onProgress(sent, total)
                        }
                    }
                }
                if (out.exists()) out.delete()
                check(tmp.renameTo(out)) { "Failed to rename ${tmp.path} -> ${out.path}" }
                out
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
        }
    }

    /**
     * The queue supplies a stable filename per job and serializes attempts. No catalog URLs
     * (which may contain private query parameters) go into the resume sidecar.
     */
    suspend fun downloadResumable(
        url: String,
        destFileName: String,
        onProgress: (bytesSent: Long, total: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val files = DownloadFiles(booksDir, destFileName)
        val candidates = listOf(url) + gutenbergMirrorAlternatives(url)
        for ((index, candidate) in candidates.withIndex()) {
            try {
                val partial = files.resumePoint(candidate)
                if (partial != null) {
                    fetch(candidate, files, partial, onProgress)?.let { return@withContext it }
                    // Range rejected or inconsistent. Try once without Range.
                    files.discard()
                }
                return@withContext fetch(candidate, files, null, onProgress)
                    ?: throw IOException("Unsolicited partial response")
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                if (index == candidates.lastIndex) throw failure
            }
        }
        throw IOException("No book available")
    }

    fun discardPartial(destFileName: String) = DownloadFiles(booksDir, destFileName).discard()

    private suspend fun fetch(
        url: String,
        files: DownloadFiles,
        partial: ResumePoint?,
        onProgress: (Long, Long) -> Unit,
    ): File? = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (partial != null) {
            request.header("Range", "bytes=${partial.offset}-").header("If-Range", partial.validator)
        }
        val call = okHttp.newCall(request.build())
        // Abort blocked reads too, including a stop while waiting for the first byte.
        continuation.invokeOnCancellation { call.cancel() }
        continuation.resumeWith(runCatching {
            call.execute().use { response ->
                continuation.context.ensureActive()
                when (response.code) {
                    200 -> files.receive(url, response, null, onProgress, continuation.context)
                    206 -> {
                        val range = partial?.verify(response) ?: return@use null
                        files.receive(url, response, range, onProgress, continuation.context)
                    }
                    412, 416 -> if (partial != null) null else throw BookDownloadException(response.code)
                    else -> throw BookDownloadException(response.code)
                }
            }
        })
    }

    private fun openDownload(url: String): Response {
        val alternatives = gutenbergMirrorAlternatives(url)
        if (alternatives.isEmpty()) return okHttp.newCall(Request.Builder().url(url).build()).execute()
        var lastFailure: IOException? = null
        for (candidate in listOf(url) + alternatives) {
            try {
                val response = okHttp.newCall(Request.Builder().url(candidate).build()).execute()
                if (response.isSuccessful || candidate == alternatives.last()) return response
                response.close()
            } catch (error: IOException) {
                lastFailure = error
            }
        }
        throw lastFailure ?: IOException("Gutenberg EPUB mirrors unavailable")
    }

    /**
     * Best-effort cover fetch. Returns the file on success or null on any failure
     * (HTTP error, IO error, network). A missing cover must never block book download.
     */
    suspend fun downloadCover(
        url: String,
        destFileName: String,
    ): File? = withContext(Dispatchers.IO) {
        runCatching {
            val response = okHttp.newCall(Request.Builder().url(url).get().build()).execute()
            response.use {
                if (!it.isSuccessful) return@runCatching null
                val out = File(booksDir, destFileName)
                val tmp = File(booksDir, "$destFileName.part")
                try {
                    it.body!!.byteStream().use { input ->
                        tmp.outputStream().use { sink -> input.copyTo(sink) }
                    }
                    if (out.exists()) out.delete()
                    if (!tmp.renameTo(out)) {
                        tmp.delete()
                        return@runCatching null
                    }
                    out
                } catch (t: Throwable) {
                    tmp.delete()
                    null
                }
            }
        }.getOrNull()
    }
}

private val strongTag = Regex("\"[!#-~]*\"")
private val byteRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)

private fun digest(url: String): String =
    MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

// RFC 9110 §8.8.2.2 allows a client to use Last-Modified as a strong validator only
// when the origin's Date establishes sufficient separation. A weak ETag can't be used.
private fun Response.validator(): String? {
    header("ETag")?.let { return it.takeIf(strongTag::matches) }
    val modified = headers.getDate("Last-Modified") ?: return null
    val date = headers.getDate("Date") ?: return null
    return header("Last-Modified")?.takeIf { date.time - modified.time >= 60_000L }
}

private data class ResumePoint(
    val offset: Long,
    val effectiveUrlHash: String,
    val validator: String,
    val total: Long,
) {
    fun verify(response: Response): VerifiedRange? {
        if (digest(response.request.url.toString()) != effectiveUrlHash) return null
        val current = response.header(if (validator.startsWith('"')) "ETag" else "Last-Modified")
        if (current != validator) return null
        val match = byteRange.matchEntire(response.header("Content-Range") ?: return null) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val size = match.groupValues[3].toLongOrNull() ?: return null
        if (start != offset || end < start || end >= size || (total >= 0 && total != size)) return null
        val length = response.body!!.contentLength()
        if (length >= 0 && length != end - start + 1) return null
        return VerifiedRange(start, end + 1, size)
    }
}

private data class VerifiedRange(val offset: Long, val endExclusive: Long, val total: Long)

private class DownloadFiles(dir: File, name: String) {
    init { require(name.isNotEmpty() && name != "." && name != ".." && File(name).name == name) }

    private val destination = File(dir, name)
    private val part = File(dir, "$name.part")
    private val metadata = File(dir, "$name.part.meta")

    fun discard() {
        metadata.delete()
        part.delete()
    }

    fun resumePoint(url: String): ResumePoint? {
        val offset = part.length()
        if (offset <= 0 || !metadata.isFile) return null
        val lines = try { metadata.readLines() } catch (_: IOException) { return null }
        if (lines.size != 4 || lines[0] != digest(url) || lines[2].isBlank()) return null
        val total = lines[3].toLongOrNull() ?: return null
        if (total != -1L && offset >= total) return null
        return ResumePoint(offset, lines[1], lines[2], total)
    }

    fun receive(
        url: String,
        response: Response,
        range: VerifiedRange?,
        onProgress: (Long, Long) -> Unit,
        context: kotlin.coroutines.CoroutineContext,
    ): File {
        if (!response.header("Content-Encoding", "identity").equals("identity", ignoreCase = true)) {
            throw IOException("Unexpected encoding for EPUB")
        }
        val body = response.body!!
        val total = range?.total ?: body.contentLength()
        var sent = range?.offset ?: 0L
        if (range != null && part.length() != sent) throw IOException("Partial download changed")
        try {
            FileOutputStream(part, range != null).use { sink ->
                if (range == null) {
                    // Truncate the part before replacing its validator, even if the server
                    // answered a conditional Range request with a new full representation.
                    metadata.delete()
                    response.validator()?.let { validator ->
                        metadata.writeText(listOf(digest(url), digest(response.request.url.toString()), validator, total).joinToString("\n"))
                    }
                }
                val input = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    context.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (range != null && n > range.endExclusive - sent) throw IOException("Overlong range")
                    sink.write(buffer, 0, n)
                    sent += n
                    onProgress(sent, total)
                }
                if (sent == 0L || (total >= 0 && sent != total)) throw IOException("Incomplete EPUB")
            }
            context.ensureActive()
            if (!part.renameTo(destination)) throw IOException("Cannot finalize book download")
            metadata.delete()
            return destination
        } finally {
            if (!metadata.isFile) part.delete()
        }
    }
}
