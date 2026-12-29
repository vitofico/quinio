package io.theficos.ereader.data.opds

import java.io.File
import java.io.IOException
import java.io.Reader
import java.lang.ref.SoftReference
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

private const val GUTENBERG = "https://www.gutenberg.org"
private const val SNAPSHOT = "/quinio-gutenberg/search.opds/"
private const val PRIMARY_MIRROR = "https://gutenberg.pglaf.org/cache/epub/"
private const val SECONDARY_MIRROR = "https://mirror.cs.odu.edu/gutenberg-epub/"
private const val PAGE_SIZE = 25
private const val MAX_BYTES = 48L * 1024 * 1024
private const val MIN_BOOKS = 10_000
private val bookId = Regex("[1-9][0-9]{0,8}")
private val detailPath = Regex("/ebooks/([1-9][0-9]{0,8})\\.opds/?")
private val mirrorBookPath = Regex("/cache/epub/([1-9][0-9]{0,8})/pg\\1-images-3\\.epub")
private val languageTerm = Regex("l\\.([a-z]{2,3}(?:-[a-z0-9]{2,8})*)")
private val wordGap = Regex("[^\\p{L}\\p{N}]+")
private val accents = Regex("\\p{M}+")
private val whitespace = Regex("\\s+")

private fun searchable(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKD).replace(accents, "")

private fun HttpUrl.isGutenberg(): Boolean =
    isHttps && host == "www.gutenberg.org" && port == 443 && username.isEmpty() && password.isEmpty()

/** Automatic fallback for the built-in public Gutenberg catalog. The cache is also usable without a Quinio account. */
class GutenbergFallback(
    private val cacheFile: File,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .build(),
    /** For the whole list, over all mirrors: a slow line that keeps moving may take this long. */
    private val refreshLimitMillis: Long = TimeUnit.SECONDS.toMillis(90),
) {
    /** Tens of thousands of books, given back when memory is short: [cacheFile] holds them too. */
    internal var snapshot = SoftReference<List<GutenbergBook>>(null)
        private set
    private var retryAfter = 0L

    internal fun feed(address: HttpUrl): OpdsFeed? {
        val request = GutenbergSearch.parse(address) ?: return null
        return gutenbergFeed(books(), request)
    }

    internal fun isSnapshotPage(address: HttpUrl): Boolean =
        address.isGutenberg() && address.encodedPath == SNAPSHOT

    fun recognises(address: HttpUrl): Boolean = GutenbergSearch.parse(address) != null

    /** Check whether the snapshot can open a catalog being added after an upstream 504. */
    fun canBrowse(address: HttpUrl): Boolean = try {
        feed(address)?.publications?.isNotEmpty() == true
    } catch (_: IOException) {
        false
    }

    @Synchronized
    private fun books(): List<GutenbergBook> {
        val now = System.currentTimeMillis()
        var books = snapshot.get() ?: try {
            if (cacheFile.isFile) cacheFile.bufferedReader().use(::readGutenbergCsv) else null
        } catch (_: IOException) {
            null // An unreadable cache is replaced by a validated snapshot.
        }
        val stale = books == null || now >= cacheFile.lastModified() + TimeUnit.DAYS.toMillis(1)
        if (stale && now >= retryAfter) {
            val fresh = refresh()
            if (fresh != null) books = fresh else retryAfter = now + TimeUnit.MINUTES.toMillis(15)
        }
        if (books !== snapshot.get()) snapshot = SoftReference(books)
        return books ?: throw IOException("No Gutenberg catalog snapshot available")
    }

    private fun refresh(): List<GutenbergBook>? {
        val parent = cacheFile.parentFile ?: return null
        parent.mkdirs()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(refreshLimitMillis)
        for (mirror in listOf(SECONDARY_MIRROR, "$GUTENBERG/cache/epub/", PRIMARY_MIRROR)) {
            val left = deadline - System.nanoTime()
            if (left <= 0) break
            var pending: File? = null
            try {
                val call = http.newCall(Request.Builder().url(mirror + "feeds/pg_catalog.csv").build())
                call.timeout().timeout(left, TimeUnit.NANOSECONDS)
                call.execute().use { response ->
                    val body = response.body
                    if (!response.isSuccessful || body == null || body.contentLength() > MAX_BYTES) return@use
                    val temporary = File.createTempFile("gutenberg", ".csv", parent)
                    pending = temporary
                    temporary.outputStream().use { output ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            var size = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                size += count
                                if (size > MAX_BYTES) throw IOException("Oversize Gutenberg CSV")
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    val books = temporary.bufferedReader().use(::readGutenbergCsv)
                    if (books.size < MIN_BOOKS) throw IOException("Incomplete Gutenberg CSV")
                    Files.move(temporary.toPath(), cacheFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    return books
                }
            } catch (_: IOException) {
                // Both mirrors publish the same file. Keep the last good copy if both fail.
            } finally {
                pending?.delete()
            }
        }
        return null
    }
}

internal data class GutenbergSearch(
    val address: HttpUrl,
    val languageCodes: Set<String>,
    val terms: List<String>,
    val start: Int,
    val id: String?,
) {
    fun page(start: Int): String = address.newBuilder()
        .encodedPath(SNAPSHOT)
        .setQueryParameter("start_index", start.toString())
        .build().toString()

    companion object {
        fun parse(address: HttpUrl): GutenbergSearch? {
            if (!address.isGutenberg()) return null
            detailPath.matchEntire(address.encodedPath)?.let {
                return if (address.query == null) GutenbergSearch(address, emptySet(), emptyList(), 1, it.groupValues[1])
                else null
            }
            if (address.encodedPath.trimEnd('/') !in setOf("/ebooks.opds", "/ebooks/search.opds", SNAPSHOT.trimEnd('/'))) return null
            if (address.queryParameterNames.any {
                    it !in setOf("query", "start_index", "sort_order") || address.queryParameterValues(it).size != 1
                }
            ) return null
            val start = address.queryParameter("start_index") ?: "1"
            val query = address.queryParameter("query").orEmpty()
            val sort = address.queryParameter("sort_order").orEmpty()
            if (query.length > 400 || start.length > 7 || !bookId.matches(start) ||
                sort !in setOf("", "release_date", "downloads")
            ) return null
            val words = searchable(query).trim().split(whitespace).filter(String::isNotEmpty)
            val (qualifiers, terms) = words.partition(languageTerm::matches)
            val wordsToMatch = terms.flatMap { it.split(wordGap) }.filter(String::isNotEmpty)
            return GutenbergSearch(address, qualifiers.map { it.removePrefix("l.") }.toSet(), wordsToMatch, start.toInt(), null)
        }
    }
}

internal data class GutenbergBook(
    val id: String,
    val title: String,
    val author: String?,
    val languages: Set<String>,
    val issued: String,
    val searchText: String,
)

internal fun gutenbergFeed(books: List<GutenbergBook>, request: GutenbergSearch): OpdsFeed {
    val matches = books.asSequence().filter { book ->
        (request.id == null || book.id == request.id) &&
            (request.languageCodes.isEmpty() || book.languages.any { it in request.languageCodes }) &&
            request.terms.all { " $it " in book.searchText }
    }.drop(request.start - 1).take(PAGE_SIZE + 1).toList()
    return OpdsFeed(
        title = "Project Gutenberg (mirror)",
        navigation = emptyList(),
        publications = matches.take(PAGE_SIZE).map { book ->
            val webUrl = "$GUTENBERG/ebooks/${book.id}"
            OpdsPublication(
                title = book.title,
                author = book.author,
                language = book.languages.firstOrNull(),
                epubDownloadHref = "${PRIMARY_MIRROR}${book.id}/pg${book.id}-images-3.epub",
                coverUrl = null,
                webUrl = webUrl,
                entryId = webUrl,
            )
        },
        nextHref = if (matches.size > PAGE_SIZE) request.page(request.start + PAGE_SIZE) else null,
        previousHref = if (request.start > 1) request.page(maxOf(1, request.start - PAGE_SIZE)) else null,
    )
}

internal fun gutenbergMirrorAlternatives(url: String): List<String> {
    val target = url.toHttpUrlOrNull() ?: return emptyList()
    if (!target.isHttps || target.host != "gutenberg.pglaf.org" || target.port != 443 ||
        target.query != null || target.username.isNotEmpty() || target.password.isNotEmpty()
    ) return emptyList()
    val id = mirrorBookPath.matchEntire(target.encodedPath)?.groupValues?.get(1) ?: return emptyList()
    return listOf("images-3", "images", "noimages").flatMap { edition ->
        listOf(PRIMARY_MIRROR, SECONDARY_MIRROR).map { mirror -> "$mirror$id/pg$id-$edition.epub" }
    }.drop(1)
}

internal fun readGutenbergCsv(input: Reader): List<GutenbergBook> {
    val rows = csvRows(input).iterator()
    val fields = if (rows.hasNext()) rows.next().map { it.removePrefix("\uFEFF") } else emptyList()
    val columns = listOf("Text#", "Type", "Issued", "Title", "Language", "Authors").associateWith(fields::indexOf)
    if (columns.values.any { it < 0 }) throw IOException("Invalid Gutenberg CSV header")
    val books = mutableListOf<GutenbergBook>()
    for (row in rows) {
        fun field(name: String): String = row.getOrNull(columns.getValue(name)).orEmpty()
        val id = field("Text#")
        val title = field("Title").trim().replace(whitespace, " ")
        if (field("Type") != "Text" || !bookId.matches(id) || title.isEmpty()) continue
        val authors = field("Authors")
        val languages = field("Language").split(';').map { it.trim().lowercase(Locale.ROOT) }
            .filter(String::isNotEmpty).toSet()
        books += GutenbergBook(
            id, title, authors.substringBefore(';').trim().ifEmpty { null },
            languages, field("Issued"), " " + searchable("$title $authors").replace(wordGap, " ") + " ",
        )
    }
    if (books.isEmpty()) throw IOException("Empty Gutenberg CSV")
    return books.sortedWith(compareByDescending<GutenbergBook> { it.issued }.thenByDescending { it.id.toInt() })
}

/** CSV fields may contain commas, doubled quotes, and embedded newlines. */
private fun csvRows(input: Reader): Sequence<List<String>> = sequence {
    val reader = input.buffered()
    val field = StringBuilder()
    val row = mutableListOf<String>()
    var quoted = false
    var next = reader.read()
    while (next >= 0) {
        val char = next.toChar()
        next = reader.read()
        when {
            char == '"' && quoted && next == '"'.code -> {
                field.append(char)
                next = reader.read()
            }
            char == '"' && (quoted || field.isEmpty()) -> quoted = !quoted
            quoted -> field.append(char)
            char == ',' -> {
                row += field.toString()
                field.setLength(0)
            }
            char == '\r' || char == '\n' -> {
                if (char == '\r' && next == '\n'.code) next = reader.read()
                row += field.toString()
                yield(row.toList())
                row.clear()
                field.setLength(0)
            }
            else -> field.append(char)
        }
    }
    if (quoted) throw IOException("Unterminated quoted Gutenberg CSV field")
    if (row.isNotEmpty() || field.isNotEmpty()) yield(row + field.toString())
}
