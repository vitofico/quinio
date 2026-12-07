package io.theficos.ereader.data.opds

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException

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
