package io.theficos.ereader.ui.reader

import android.content.SharedPreferences
import io.theficos.ereader.data.library.PauseConflict
import io.theficos.ereader.data.library.SharedPauseBookmark
import io.theficos.ereader.data.library.SharedPauseState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

data class PauseSharingState(
    val available: Boolean = false, val enabled: Boolean = false, val busy: Boolean = false,
    val failed: Boolean = false, val conflict: Boolean = false, val remote: SharedPauseState? = null,
)

/** Explicit per-edition consent and a persisted merge baseline protect both offline copies. */
internal class PauseNoteSharing(
    private val book: String, owner: String, private val prefs: SharedPreferences,
    private val scope: CoroutineScope, private val isCurrent: () -> Boolean,
    private val get: suspend () -> SharedPauseState,
    private val put: suspend (Long, SharedPauseBookmark?) -> SharedPauseState,
    private val applyRemote: suspend (SharedPauseBookmark?) -> Unit,
) {
    private val key = "pause:$owner:$book:"
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(PauseSharingState(available = true, enabled = prefs.getBoolean(key + "enabled", false)))
    val state = _state.asStateFlow()
    private var local: SharedPauseBookmark? = null
    private var attached = false
    private var work: Job? = null
    private var version = 0L
    private var baseline = runCatching { prefs.getString(key + "baseline", null)?.let { json.decodeFromString(SharedPauseState.serializer(), it) } }.getOrNull()

    fun localChanged(bookmark: SharedPauseBookmark?) {
        if (attached && local == bookmark) return
        attached = true; local = bookmark; version++
        if (state.value.enabled) synchronize()
    }

    fun setEnabled(enabled: Boolean) {
        if (!isCurrent()) return
        prefs.edit().putBoolean(key + "enabled", enabled).apply()
        _state.value = _state.value.copy(enabled = enabled, failed = false, conflict = false)
        if (enabled && attached) synchronize()
        if (!enabled) { work?.cancel(); _state.value = _state.value.copy(busy = false) }
    }

    fun synchronize(forceLocal: Boolean = false) {
        if (!attached || !state.value.enabled || !isCurrent() || work?.isActive == true) return
        val mine = version
        val desired = local
        _state.value = _state.value.copy(busy = true, failed = false)
        work = scope.launch {
            try {
                val remote = if (forceLocal) state.value.remote ?: get() else get()
                if (!isCurrent() || !state.value.enabled) return@launch
                val base = baseline?.bookmark
                when {
                    remote.bookmark == desired -> acknowledge(remote)
                    forceLocal || remote.bookmark == base -> acknowledge(put(remote.revision, desired))
                    else -> _state.value = _state.value.copy(conflict = true, remote = remote)
                }
            } catch (conflict: PauseConflict) {
                if (isCurrent()) {
                    if (conflict.current.bookmark == desired) acknowledge(conflict.current)
                    else _state.value = _state.value.copy(conflict = true, remote = conflict.current)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (isCurrent()) _state.value = _state.value.copy(failed = true) }
            finally {
                _state.value = _state.value.copy(busy = false)
                work = null
                // A local save during the request is a new intent; process it after this one.
                if (mine != version && state.value.enabled && !state.value.conflict && isCurrent()) synchronize()
            }
        }
    }

    fun useRemote() {
        val remote = state.value.remote ?: return
        if (!isCurrent() || !state.value.enabled || work?.isActive == true) return
        _state.value = _state.value.copy(busy = true, failed = false)
        work = scope.launch {
            try {
                applyRemote(remote.bookmark)
                if (isCurrent()) { local = remote.bookmark; version++; acknowledge(remote) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (isCurrent()) _state.value = _state.value.copy(failed = true) }
            finally { work = null; _state.value = _state.value.copy(busy = false) }
        }
    }

    private fun acknowledge(remote: SharedPauseState) {
        if (!isCurrent()) return
        prefs.edit().putString(key + "baseline", json.encodeToString(SharedPauseState.serializer(), remote)).apply()
        baseline = remote
        _state.value = _state.value.copy(conflict = false, failed = false, remote = remote)
    }
}
