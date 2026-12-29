package io.theficos.ereader.data.sync

import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.WorkInfo.State
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SyncWorkTest {
    private fun info(state: State, attempts: Int = 0) =
        WorkInfo(UUID.randomUUID(), state, emptySet(), Data.EMPTY, Data.EMPTY, attempts)

    @Test fun `queued work waits for a connection, a retry does not claim to`() {
        assertThat(syncWorkOf(emptyList())).isEqualTo(SyncWork.IDLE)
        assertThat(syncWorkOf(listOf(info(State.SUCCEEDED)))).isEqualTo(SyncWork.IDLE)
        assertThat(syncWorkOf(listOf(info(State.ENQUEUED)))).isEqualTo(SyncWork.WAITING)
        assertThat(syncWorkOf(listOf(info(State.ENQUEUED, attempts = 1)))).isEqualTo(SyncWork.IDLE)
        assertThat(syncWorkOf(listOf(info(State.RUNNING), info(State.BLOCKED)))).isEqualTo(SyncWork.RUNNING)
    }
}
