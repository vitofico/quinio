package io.theficos.ereader.data.library

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class LibraryUploaderTest {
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
