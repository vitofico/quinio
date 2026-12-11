package io.theficos.ereader.data.library

import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.Test

class LibraryUploaderTest {
    @Test fun `offline import survives mirror failures and the next pass retries`() = runTest {
        for (error in listOf(IOException("offline"), LibraryHttpException(503, ""), SerializationException("invalid response"))) {
            var attempts = 0
            val uploader = LibraryUploader(backgroundScope) {
                if (++attempts == 1) throw error
                UploadResult(1, 1, false)
            }
            val job = uploader.enqueueOne(42)
            job.join()
            assertThat(job.isCancelled).isFalse()
            assertThat(uploader.runOnce()).isEqualTo(UploadResult(1, 1, false))
            assertThat(attempts).isEqualTo(2)
        }
    }

    @Test fun `account cancellation still cancels the import mirror job`() = runTest {
        val uploader = LibraryUploader(backgroundScope) { throw CancellationException("account changed") }
        val job = uploader.enqueueOne(42)
        job.join()
        assertThat(job.isCancelled).isTrue()
    }

    @Test fun `foreground and import entry points invoke the shared mirror`() = runTest {
        var calls = 0
        val result = UploadResult(3, 2, false)
        val uploader = LibraryUploader(backgroundScope) { calls++; result }
        assertThat(uploader.runOnce()).isEqualTo(result)
        uploader.enqueueOne(42).join()
        assertThat(calls).isEqualTo(2)
    }

    @Test fun `unauthorized result remains explicit for foreground callers`() = runTest {
        val uploader = LibraryUploader(backgroundScope) { throw LibraryHttpException(401, "") }
        assertThat(uploader.runOnce().abortedOnAuth).isTrue()
    }
}
