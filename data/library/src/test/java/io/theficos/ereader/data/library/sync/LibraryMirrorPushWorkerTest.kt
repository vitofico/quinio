package io.theficos.ereader.data.library.sync

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.data.library.LibraryHttpException
import io.theficos.ereader.data.library.UploadResult
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LibraryMirrorPushWorkerTest {
    @After fun cleanup() { LibraryMirrorPushDependencies.holder = null }
    private fun holder(run: suspend () -> UploadResult) =
        LibraryMirrorPushDependencies.Holder({ "Bibliothek" }, { "Wird synchronisiert" }, run)
    private fun worker() = TestListenableWorkerBuilder<LibraryMirrorPushWorker>(ApplicationProvider.getApplicationContext()).build()

    @Test @Config(sdk = [28]) fun `expedited work has a foreground notification on Android 9, in the app's words`() = runTest {
        LibraryMirrorPushDependencies.holder = holder { error("Not run") }
        val info = worker().getForegroundInfo()
        assertThat(info.notificationId).isEqualTo(4202)
        assertThat(info.notification.extras.getString(Notification.EXTRA_TITLE)).isEqualTo("Wird synchronisiert")
        val channels = ApplicationProvider.getApplicationContext<Application>().getSystemService(NotificationManager::class.java)
        assertThat(channels.getNotificationChannel(info.notification.channelId).name).isEqualTo("Bibliothek")
    }

    @Test fun `successful mirror completes and missing dependencies fail`() = runTest {
        assertThat(worker().doWork()).isEqualTo(ListenableWorker.Result.failure())
        LibraryMirrorPushDependencies.holder = holder { UploadResult(1, 1, false) }
        assertThat(worker().doWork()).isEqualTo(ListenableWorker.Result.success())
    }

    @Test fun `retry only transient failures and require user action for rejected payloads`() = runTest {
        for (code in listOf(401, 403, 409, 422, 429, 500, 503)) {
            LibraryMirrorPushDependencies.holder = holder { throw LibraryHttpException(code, "") }
            assertThat(worker().doWork()).isEqualTo(if (code == 429 || code >= 500) ListenableWorker.Result.retry() else ListenableWorker.Result.failure())
        }
        LibraryMirrorPushDependencies.holder = holder { throw IOException("offline") }
        assertThat(worker().doWork()).isEqualTo(ListenableWorker.Result.retry())
    }

    @Test(expected = CancellationException::class) fun `account cancellation is never swallowed`() = runTest {
        LibraryMirrorPushDependencies.holder = holder { throw CancellationException() }
        worker().doWork()
    }
}
