package io.theficos.ereader.reader

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** Only explicitly changed typography belongs to an edition; appearance and input stay global. */
class EditionTypographyStore(private val prefs: SharedPreferences) {
    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()

    fun enabled(key: String) = prefs.contains(key)

    fun effective(key: String?, defaults: ReaderPreferences): ReaderPreferences {
        if (key == null) return defaults
        val json = runCatching { JSONObject(prefs.getString(key, null) ?: return defaults) }.getOrNull() ?: return defaults
        return runCatching {
            defaults.copy(
                fontScale = if (json.has("size")) json.getDouble("size") else defaults.fontScale,
                fontFamily = if (json.has("font")) ReaderFontFamily.valueOf(json.getString("font")) else defaults.fontFamily,
                lineSpacing = if (json.has("line")) json.getDouble("line") else defaults.lineSpacing,
                pageMargins = if (json.has("margin")) json.getDouble("margin") else defaults.pageMargins,
                paragraphIndent = if (json.has("indent")) json.optDouble("indent").takeIf { it.isFinite() } else defaults.paragraphIndent,
                paragraphSpacing = if (json.has("spacing")) json.optDouble("spacing").takeIf { it.isFinite() } else defaults.paragraphSpacing,
                usePublisherStyles = if (json.has("publisher")) json.getBoolean("publisher") else defaults.usePublisherStyles,
            )
        }.getOrDefault(defaults)
    }

    fun enable(key: String) { if (!enabled(key)) write(key, JSONObject()) }
    fun reset(key: String) { prefs.edit().remove(key).apply(); _revision.value++ }

    fun update(key: String, previous: ReaderPreferences, next: ReaderPreferences) {
        val json = runCatching { JSONObject(prefs.getString(key, "{}")!!) }.getOrDefault(JSONObject())
        fun change(name: String, before: Any?, after: Any?) { if (before != after) json.put(name, after ?: JSONObject.NULL) }
        change("size", previous.fontScale, next.fontScale)
        change("font", previous.fontFamily.name, next.fontFamily.name)
        change("line", previous.lineSpacing, next.lineSpacing)
        change("margin", previous.pageMargins, next.pageMargins)
        change("indent", previous.paragraphIndent, next.paragraphIndent)
        change("spacing", previous.paragraphSpacing, next.paragraphSpacing)
        change("publisher", previous.usePublisherStyles, next.usePublisherStyles)
        write(key, json)
    }

    private fun write(key: String, json: JSONObject) { prefs.edit().putString(key, json.toString()).apply(); _revision.value++ }
}
