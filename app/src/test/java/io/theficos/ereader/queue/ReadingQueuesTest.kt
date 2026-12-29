package io.theficos.ereader.queue

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkManager
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.library.sync.LibraryMirrorPushDependencies
import io.theficos.ereader.data.local.db.EReaderDatabase
import io.theficos.ereader.data.sync.SyncDependencies
import io.theficos.ereader.di.AppContainer
import io.theficos.ereader.ui.catalog.FakeAndroidKeyStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ReadingQueuesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val work = try {
        WorkManager.getInstance(context)
    } catch (_: IllegalStateException) {
        WorkManager.initialize(context, Configuration.Builder().build())
        WorkManager.getInstance(context)
    }

    /** The network that each scheduled run of the queue waits for. */
    private fun waitsFor() = work.getWorkInfosForUniqueWork("reading-queue").get(10, TimeUnit.SECONDS)
        .map { it.constraints.requiredNetworkType }.toSet()

    private suspend fun awaitWaitingFor(type: NetworkType) = withTimeout(10_000) {
        while (waitsFor() != setOf(type)) delay(20)
    }

    private fun connect(transport: Int): NetworkCapabilities {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(transport)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)
        return capabilities
    }

    @Test fun `a queue held for Wi-Fi waits for the system and any Wi-Fi wakes it`() = runBlocking {
        FakeAndroidKeyStore.setup()
        connect(NetworkCapabilities.TRANSPORT_CELLULAR)
        assertThat(connectivity.isActiveNetworkMetered).isTrue()
        val db = Room.inMemoryDatabaseBuilder(context, EReaderDatabase::class.java).allowMainThreadQueries().build()
        val previousSync = SyncDependencies.holder
        val previousLibrary = LibraryMirrorPushDependencies.holder
        val container = AppContainer(context, db)
        try {
            container.credentialStore.clear()
            val queues = container.queues
            queues.start()
            val store = queues.store(container.highlightRepository.ownerScope)
            store.setWifiOnly(true)
            store.add(QueueItem("One", "Author", source = QueueSource.INSIGHTS))
            awaitWaitingFor(NetworkType.UNMETERED)

            // A run that finds itself without Wi-Fi leaves the book waiting for the system again.
            queues.drain()
            assertThat(waitsFor()).containsExactly(NetworkType.UNMETERED)
            assertThat(store.state.value.items.single().status).isEqualTo(QueueStatus.PENDING)

            // A Wi-Fi marked as metered never satisfies WorkManager's unmetered constraint.
            val wifi = connect(NetworkCapabilities.TRANSPORT_WIFI)
            shadowOf(connectivity).networkCallbacks.toList().forEach {
                it.onCapabilitiesChanged(checkNotNull(connectivity.activeNetwork), wifi)
            }
            awaitWaitingFor(NetworkType.CONNECTED)
        } finally {
            container.appScope.coroutineContext[Job]?.cancelAndJoin()
            container.libraryUploaderScope.coroutineContext[Job]?.cancelAndJoin()
            work.cancelAllWork().result.get(10, TimeUnit.SECONDS)
            SyncDependencies.holder = previousSync
            LibraryMirrorPushDependencies.holder = previousLibrary
            db.close()
        }
    }
}
