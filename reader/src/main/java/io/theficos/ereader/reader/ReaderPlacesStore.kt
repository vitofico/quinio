package io.theficos.ereader.reader

import android.content.SharedPreferences
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Private, account-scoped named places, independent of the single pause question. */
data class ReaderPlace(val id: String, val name: String, val locator: String)
class ReaderPlacesStore(private val prefs: SharedPreferences) {
    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()
    private fun key(book: String, owner: String) = JSONObject().put("book", book).put("owner", owner).toString()
    fun places(book: String, owner: String): List<ReaderPlace> = runCatching {
        val json = JSONArray(prefs.getString(key(book, owner), "[]"))
        (0 until json.length()).map { i -> json.getJSONObject(i).let { ReaderPlace(it.getString("id"), it.getString("name"), it.getString("locator")) } }
    }.getOrDefault(emptyList())
    @Synchronized fun save(book: String, owner: String, name: String, locator: String, id: String = UUID.randomUUID().toString()) {
        require(name.isNotBlank() && locator.isNotBlank())
        val current = places(book, owner)
        val next = ReaderPlace(id, name.trim().take(200), locator)
        write(book, owner, current.filterNot { it.id == id } + next)
    }
    @Synchronized fun rename(book: String, owner: String, id: String, name: String) {
        require(name.isNotBlank())
        val current = places(book, owner)
        check(current.any { it.id == id })
        write(book, owner, current.map { if (it.id == id) it.copy(name = name.trim().take(200)) else it })
    }
    @Synchronized fun remove(book: String, owner: String, id: String) = write(book, owner, places(book, owner).filterNot { it.id == id })
    private fun write(book: String, owner: String, items: List<ReaderPlace>) {
        val json = JSONArray().apply { items.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("locator", it.locator)) } }
        // Synchronous persistence happens on the caller's IO dispatcher before reporting success.
        check(prefs.edit().putString(key(book, owner), json.toString()).commit())
        _revision.value++
    }
}
