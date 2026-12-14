package io.theficos.ereader.queue

import io.theficos.ereader.core.metadata.Isbn
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody

internal enum class OfferProtection { RESTRICTED, UNKNOWN, WATERMARK, FREE }

internal data class EbooksOffer(
    val title: String,
    val author: String?,
    val url: String,
    val protection: OfferProtection,
    val price: String? = null,
    val isbns: List<String> = emptyList(),
)

// Deliberately separate from OPDS and account clients. Never send catalog headers to the store.
private val ebooksClient by lazy {
    OkHttpClient.Builder()
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
}

internal suspend fun searchEbooks(title: String, author: String?, country: String): List<EbooksOffer> =
    withContext(Dispatchers.IO) {
        ebooksClient.newCall(ebooksRequest(title, author, country)).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Store search failed: ${response.code}")
            parseEbooks(response.body ?: throw IOException("Missing response"), country)
        }
    }

internal fun ebooksRequest(title: String, author: String?, country: String): Request {
    require(country.matches(Regex("[a-zA-Z]{2}")) && title.isNotBlank())
    val url = "https://api.ebooks.com/v2/".toHttpUrl().newBuilder()
        .addPathSegment(country.uppercase())
        .addPathSegments("book/search")
        .addQueryParameter("title", title.trim().take(150))
        .apply {
            if (!author.isNullOrBlank()) addQueryParameter("author", author.trim().take(150))
        }
        .build()
    return Request.Builder().url(url).build()
}

private const val MAX_BYTES = 512L * 1024
private val bookPath = Regex("/[a-zA-Z]{2}-[a-zA-Z]{2}/book/[0-9]+(?:/[^/]*)*")

internal fun parseEbooks(body: ResponseBody, country: String): List<EbooksOffer> {
    val source = body.source()
    if (body.contentLength() > MAX_BYTES || source.request(MAX_BYTES + 1)) {
        throw IOException("Store response too large")
    }
    val books = Json.parseToJsonElement(source.readUtf8()).jsonObject.getValue("results").jsonArray
    return books.asSequence().mapNotNull { entry ->
        val book = entry as? JsonObject ?: return@mapNotNull null
        val formats = book["formats"] as? JsonObject ?: return@mapNotNull null
        if (formats["epub"] != JsonPrimitive(true)) return@mapNotNull null
        val url = book.text("storefrontUrl")?.toHttpUrlOrNull() ?: return@mapNotNull null
        if (!url.isHttps || url.host != "www.ebooks.com" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() ||
            !url.pathSegments.first().endsWith("-$country", ignoreCase = true) ||
            url.query != null || url.fragment != null || !bookPath.matches(url.encodedPath)
        ) return@mapNotNull null
        val title = book.text("title") ?: return@mapNotNull null
        val author = (book["authors"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.text("name") }
            ?.joinToString(", ")?.ifBlank { null }
        val drm = book["drm"] as? JsonObject
        // Availability is reported for the book as a whole, not for individual formats.
        val protection = when (drm?.get("drmFreeAvailable")) {
            JsonPrimitive(false) -> OfferProtection.RESTRICTED
            JsonPrimitive(true) -> when {
                formats["pdf"] != JsonPrimitive(false) -> OfferProtection.UNKNOWN
                drm?.text("drmFreeType").equals("Watermarked", ignoreCase = true) -> OfferProtection.WATERMARK
                else -> OfferProtection.FREE
            }
            else -> OfferProtection.UNKNOWN
        }
        val price = (book["price"] as? JsonObject)?.takeIf {
            val region = it.text("countryCode")
            region == null || region.equals(country, ignoreCase = true)
        }?.let {
            it.text("localisedValue") ?: run {
                val value = (it["value"] as? JsonPrimitive)?.content?.toBigDecimalOrNull()
                val currency = it.text("currency")
                if (value != null && currency != null) "$value $currency" else null
            }
        }
        val isbns = (book["isbns"] as? JsonArray)?.mapNotNull {
            Isbn.toIsbn13((it as? JsonPrimitive)?.contentOrNull)
        }.orEmpty().distinct()
        EbooksOffer(title, author, url.toString(), protection, price, isbns)
    }.sortedBy { offer ->
        when (offer.protection) {
            OfferProtection.FREE, OfferProtection.WATERMARK -> 0
            OfferProtection.UNKNOWN -> 1
            OfferProtection.RESTRICTED -> 2
        }
    }.take(5).toList()
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)
    ?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
