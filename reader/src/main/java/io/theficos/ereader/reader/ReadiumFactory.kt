package io.theficos.ereader.reader

import android.util.Log
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.services.search.searchServiceFactory
import org.readium.r2.shared.publication.services.search.StringSearchService
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Error
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.data.ReadError
import org.readium.r2.shared.util.file.FileSystemError
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.resource.Resource
import org.readium.r2.shared.util.resource.TransformingContainer
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.File

class ReadiumFactory(context: Context) {

    private val appContext = context.applicationContext
    private val httpClient = DefaultHttpClient()
    private val assetRetriever = AssetRetriever(appContext.contentResolver, httpClient)
    private val publicationOpener = PublicationOpener(
        publicationParser = DefaultPublicationParser(
            context = appContext,
            httpClient = httpClient,
            assetRetriever = assetRetriever,
            pdfFactory = null,
        ),
    )
    private val xhtmlVerdicts = XhtmlVerdicts(File(appContext.cacheDir, "xhtml-verdicts"))

    private companion object {
        const val TAG = "ReadiumFactory"
    }

    /**
     * The caller closes the publication, which holds the file open. Neither the log nor an error
     * from here names the book or its path: both end up in bug reports.
     */
    suspend fun open(asset: EpubAsset): Publication = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        val retrieveResult = assetRetriever.retrieve(asset.file)
        val readiumAsset = retrieveResult.getOrNull()
            ?: error("The file could not be read: ${kinds(retrieveResult.failureOrNull())}")
        // Readium 3.0.0 calls this per-call hook twice on the same builder (the parameter
        // shadows its constructor-level hook, which never runs), so only the first call reads
        // the book.
        var prepared = false
        val openResult = publicationOpener.open(
            asset = readiumAsset,
            allowUserInteraction = false,
            onCreatePublication = {
                if (!prepared) {
                    prepared = true
                    prepareDocuments(asset.file)
                    servicesBuilder.searchServiceFactory = StringSearchService.createDefaultFactory()
                }
            },
        )
        val publication = openResult.getOrNull()
            ?: error("The file is not a readable book: ${kinds(openResult.failureOrNull())}")
        Log.d(TAG, "opened in ${(System.nanoTime() - started) / 1_000_000} ms")
        publication
    }

    /** An error's own message can hold the path, so only its kind and those of its causes are kept. */
    private fun kinds(failure: Error?): String =
        generateSequence(failure) { it.cause }.joinToString(" < ") { it.javaClass.name.substringAfterLast('.') }

    /**
     * Serves every document in UTF-8, and hands the XHTML documents the WebView's XML parser
     * would reject to its HTML parser instead, written so HTML reads their empty elements right.
     */
    private fun Publication.Builder.prepareDocuments(book: File) {
        val started = System.nanoTime()
        val cached = xhtmlVerdicts[book]
        // The check reads each document as the WebView will get it, in UTF-8.
        val malformed = cached
            ?: runBlocking { manifest.malformedXhtml(container.servingDocuments(manifest)) }
                .also { xhtmlVerdicts[book] = it }
        val source = if (cached != null) "cached" else "checked in ${(System.nanoTime() - started) / 1_000_000} ms"
        Log.i(TAG, "relaxXhtml: ${malformed.size} XHTML documents need the HTML parser ($source)")
        manifest = manifest.relaxing(malformed)
        container = container.servingDocuments(manifest).failingOnceClosed()
    }
}

/**
 * A page can still be loading when its book is closed. Readium's ZIP reader then throws where
 * nothing in the WebView's threads catches it, so a read of a closed book fails like any other.
 */
private fun Container<Resource>.failingOnceClosed(): Container<Resource> =
    TransformingContainer(this) { _, resource ->
        object : Resource by resource {
            override suspend fun read(range: LongRange?): Try<ByteArray, ReadError> = try {
                resource.read(range)
            } catch (closed: IllegalStateException) {
                if (closed is CancellationException) throw closed
                Try.failure(ReadError.Access(FileSystemError.IO(closed)))
            }
        }
    }
