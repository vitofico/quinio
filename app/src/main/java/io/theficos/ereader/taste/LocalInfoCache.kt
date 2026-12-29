package io.theficos.ereader.taste

import io.theficos.ereader.core.metadata.OpfMetadataExtractor
import io.theficos.ereader.core.metadata.readOpfBytes
import java.io.File
import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * What the estimates need from an EPUB itself. [sampled] once its text was read for [difficulty],
 * [failed] when the book could not be read.
 */
@Serializable
internal data class LocalInfo(
    val subjects: List<String>, val language: String?, val difficulty: String?, val sampled: Boolean,
    @Transient val failed: Boolean = false,
)

internal fun inspect(file: File, read: Boolean): LocalInfo {
    val metadata = runCatching { readOpfBytes(file)?.let { OpfMetadataExtractor.extract(it, "") } }.getOrNull()
    val difficulty = if (read) runCatching { sample(file) } else null
    return LocalInfo(
        metadata?.subjects.orEmpty().take(32), metadata?.language, difficulty?.getOrNull(), read,
        failed = metadata == null || difficulty?.exceptionOrNull() is IOException,
    )
}

/** Raise when [inspect] starts to give other results for the same book. */
private const val VERSION = 1

@Serializable
private data class StoredInfo(val version: Int, val books: Map<String, LocalInfo>)

/**
 * [LocalInfo] by content hash, kept in [file] between app starts: a book's bytes never change under
 * its hash. A book that could not be read is tried again after the next start. Losing the file only
 * means opening the books again. For one caller at a time.
 */
internal class LocalInfoCache(
    private val file: File,
    private val version: Int = VERSION,
    private val inspect: (File, Boolean) -> LocalInfo = ::inspect,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var changed = false
    private val books by lazy {
        val stored = try {
            json.decodeFromString<StoredInfo>(file.readText())
        } catch (_: IOException) { null
        } catch (_: SerializationException) { null }
        stored?.takeIf { it.version == version }?.books.orEmpty().toMutableMap()
    }

    /** The record of the book [hash] in [epub], or null when it is not on this device. */
    fun get(hash: String, epub: File, read: Boolean): LocalInfo? {
        books[hash]?.takeIf { it.sampled || !read }?.let { return it }
        if (!epub.isFile) return null
        return inspect(epub, read).also {
            books[hash] = it
            changed = true
        }
    }

    fun retain(hashes: Set<String>) {
        if (books.keys.retainAll(hashes)) changed = true
    }

    fun save() {
        if (!changed) return
        val part = File(file.path + ".part")
        try {
            part.writeText(json.encodeToString(StoredInfo(version, books.filterValues { !it.failed })))
            if (part.renameTo(file)) changed = false
        } catch (_: IOException) {
            part.delete()
        }
    }
}
