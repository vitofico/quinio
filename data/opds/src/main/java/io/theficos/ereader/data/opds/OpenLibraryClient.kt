package io.theficos.ereader.data.opds

import io.theficos.ereader.core.metadata.MetadataBundle
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * On-device ISBN -> MetadataBundle lookup via the OpenLibrary Books API.
 * Plain OkHttp with NO account auth (talks to a third-party host).
 */
class OpenLibraryClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build(),
    private val baseUrl: String = "https://openlibrary.org",
) {
    /** Null when Open Library has no record for the ISBN; an [IOException] when it could not say. */
    fun lookupByIsbn(isbn13: String): MetadataBundle? {
        // /api/books.json, not /api/books: Open Library now answers 404 to every
        // query on the bare path, which made every scan end in "No book found".
        val url = "$baseUrl/api/books.json?bibkeys=ISBN:$isbn13&jscmd=data"
        val req = Request.Builder().url(url)
            .header("User-Agent", "QuinioAndroid (book-scan)")
            .header("Accept", "application/json")
            .get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Open Library answered ${resp.code}")
            val root = try {
                Json.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject
            } catch (e: SerializationException) {
                throw IOException("Unreadable Open Library answer", e)
            } ?: throw IOException("Unexpected Open Library answer")
            val rec = root["ISBN:$isbn13"] as? JsonObject ?: return null
            val title = rec["title"].text() ?: return null
            return MetadataBundle(
                title = title,
                author = (rec["authors"] as? JsonArray)?.firstOrNull().name(),
                isbn = isbn13,
                subjects = (rec["subjects"] as? JsonArray)?.mapNotNull { it.name() }.orEmpty(),
            )
        }
    }

    private fun JsonElement?.name(): String? = (this as? JsonObject)?.get("name").text()

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.contentOrNull
}
