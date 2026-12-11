package io.theficos.ereader.data.library

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable data class SharedPauseBookmark(val locator: String, val note: String, val passage: String)
@Serializable data class SharedPauseState(val revision: Long = 0, val bookmark: SharedPauseBookmark? = null)
@Serializable private data class PauseUpdate(@SerialName("expected_revision") val expectedRevision: Long, val bookmark: SharedPauseBookmark?)
@Serializable private data class PauseConflictBody(val current: SharedPauseState)
class PauseConflict(val current: SharedPauseState) : Exception("Pause note changed on another device")

/** A client is constructed with one account's URL and HTTP credentials, never a mutable provider. */
class PauseClient(private val baseUrl: String, private val http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun request(hash: String) = Request.Builder().url((baseUrl.trimEnd('/') + "/library/v1/pause").toHttpUrl().newBuilder().addPathSegment(hash).build())
    suspend fun get(hash: String): SharedPauseState = execute(request(hash).get().build())
    suspend fun put(hash: String, expectedRevision: Long, bookmark: SharedPauseBookmark?): SharedPauseState {
        val body = json.encodeToString(PauseUpdate.serializer(), PauseUpdate(expectedRevision, bookmark))
        return execute(request(hash).put(body.toRequestBody("application/json; charset=utf-8".toMediaType())).build())
    }
    private suspend fun execute(request: Request): SharedPauseState = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (response.code == 409) throw PauseConflict(json.decodeFromString(PauseConflictBody.serializer(), body).current)
            if (!response.isSuccessful) throw LibraryHttpException(response.code, "Pause note request failed")
            json.decodeFromString(SharedPauseState.serializer(), body)
        }
    }
}
