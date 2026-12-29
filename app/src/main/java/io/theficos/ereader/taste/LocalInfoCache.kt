package io.theficos.ereader.taste

import io.theficos.ereader.core.metadata.readOpfBundle
import java.io.File
import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What the estimates need from an EPUB itself. [sampled] once its text was read for [difficulty]. */
@Serializable
internal data class LocalInfo(val subjects: List<String>, val language: String?, val difficulty: String?, val sampled: Boolean)

internal fun inspect(file: File, read: Boolean): LocalInfo {
    val metadata = runCatching { readOpfBundle(file, "") }.getOrNull()
    val difficulty = if (read) runCatching { sample(file) }.getOrNull() else null
    return LocalInfo(metadata?.subjects.orEmpty().take(32), metadata?.language, difficulty, read)
}

/** Raise when [inspect] starts to give other results for the same book. */
private const val VERSION = 1

@Serializable
private data class StoredInfo(val version: Int, val books: Map<String, LocalInfo>)

/**
 * [LocalInfo] by content hash, kept in [file] between app starts: a book's bytes never change under
 * its hash. Losing the file only means opening the books again. For one caller at a time.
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
            part.writeText(json.encodeToString(StoredInfo(version, books)))
            if (part.renameTo(file)) changed = false
        } catch (_: IOException) {
            part.delete()
        }
    }
}
