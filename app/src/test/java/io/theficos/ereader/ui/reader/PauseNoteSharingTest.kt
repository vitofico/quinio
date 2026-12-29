package io.theficos.ereader.ui.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.library.PauseConflict
import io.theficos.ereader.data.library.SharedPauseBookmark
import io.theficos.ereader.data.library.SharedPauseState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class PauseNoteSharingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("pause-sharing-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
    private val local = SharedPauseBookmark("local-locator", "Local question", "Local passage")
    private val foreign = SharedPauseBookmark("remote-locator", "Remote question", "Remote passage")

    @Test fun `sharing is off until chosen and existing remote content requires a conflict choice`() = runTest {
        var calls = 0
        var writes = 0
        var applied: SharedPauseBookmark? = null
        val sharing = PauseNoteSharing("hash", "a", prefs, backgroundScope, { true },
            get = { calls++; SharedPauseState(4, foreign) },
            put = { _, value -> writes++; SharedPauseState(5, value) }, applyRemote = { applied = it })
        sharing.localChanged(local); runCurrent()
        assertThat(calls).isEqualTo(0)
        sharing.setEnabled(true); runCurrent()
        assertThat(sharing.state.value.conflict).isTrue()
        assertThat(writes).isEqualTo(0)
        assertThat(applied).isNull()
        sharing.useRemote(); runCurrent()
        assertThat(applied).isEqualTo(foreign)
        assertThat(sharing.state.value.conflict).isFalse()
    }

    @Test fun `offline changes merge against a persisted baseline and CAS failure preserves both copies`() = runTest {
        var remote = SharedPauseState()
        var reject = false
        val puts = mutableListOf<Long>()
        val sharing = PauseNoteSharing("hash", "a", prefs, backgroundScope, { true },
            get = { remote }, put = { revision, value ->
                puts += revision
                if (reject) throw PauseConflict(SharedPauseState(9, foreign))
                SharedPauseState(revision + 1, value).also { remote = it }
            }, applyRemote = {})
        sharing.localChanged(local); sharing.setEnabled(true); runCurrent()
        assertThat(remote.bookmark).isEqualTo(local)
        assertThat(puts).containsExactly(0L)
        reject = true
        sharing.localChanged(local.copy(note = "Changed offline")); runCurrent()
        assertThat(sharing.state.value.conflict).isTrue()
        assertThat(sharing.state.value.remote?.bookmark).isEqualTo(foreign)
        assertThat(remote.bookmark).isEqualTo(local)
        assertThat(puts).containsExactly(0L, 1L).inOrder()
        assertThat(sharing.state.value.failed).isFalse()
    }

    @Test fun `a late fetch after an account switch cannot send or apply a note`() = runTest {
        var current = true
        var writes = 0
        val response = CompletableDeferred<SharedPauseState>()
        val sharing = PauseNoteSharing("hash", "a", prefs, backgroundScope, { current },
            get = { response.await() }, put = { _, value -> writes++; SharedPauseState(1, value) }, applyRemote = { error("wrong account") })
        sharing.localChanged(local); sharing.setEnabled(true); runCurrent()
        current = false
        response.complete(SharedPauseState()); runCurrent()
        assertThat(writes).isEqualTo(0)
    }

    @Test fun `a successful push whose response was lost is acknowledged on retry without overwriting remote changes`() = runTest {
        var remote = SharedPauseState()
        var writes = 0
        val sharing = PauseNoteSharing("hash", "a", prefs, backgroundScope, { true },
            get = { remote }, put = { _, value -> writes++; remote = SharedPauseState(1, value); error("response lost") }, applyRemote = {})
        sharing.localChanged(local); sharing.setEnabled(true); runCurrent()
        assertThat(sharing.state.value.failed).isTrue()
        sharing.synchronize(); runCurrent()
        assertThat(sharing.state.value.failed).isFalse()
        assertThat(writes).isEqualTo(1)
    }
}
