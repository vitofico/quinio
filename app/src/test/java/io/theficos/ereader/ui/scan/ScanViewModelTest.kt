package io.theficos.ereader.ui.scan

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.metadata.MetadataBundle
import io.theficos.ereader.data.library.AffinityRequestBody
import io.theficos.ereader.data.library.AffinityResponse
import io.theficos.ereader.data.library.LibraryHttpException
import io.theficos.ereader.ui.uiText
import io.theficos.quire.R
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ScanViewModelTest {

    // A valid ISBN-13 (978-0-306-40615-7).
    private val isbn13 = "9780306406157"
    // The ISBN-10 form of the same book (0-306-40615-2).
    private val isbn10 = "0306406152"

    private val bundle = MetadataBundle(title = "Some Book", author = "Some Author")

    private val affinity = AffinityResponse(
        affinityVersion = 1,
        owned = null,
        score = 42,
        band = "maybe",
        reasons = emptyList(),
        generatedAt = "2026-05-29T00:00:00Z",
    )

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test fun `invalid isbn transitions to InvalidIsbn`() = runTest {
        val vm = ScanViewModel(
            lookup = { error("lookup should not be called") },
            runAffinity = { error("affinity should not be called") },
            onReauth = { error("onReauth should not be called") },
        )
        vm.onIsbnSubmitted("not-an-isbn")
        assertThat(vm.state.value).isEqualTo(ScanUiState.InvalidIsbn)
    }

    @Test fun `valid isbn with lookup miss transitions to NotFound`() = runTest {
        val vm = ScanViewModel(
            lookup = { null },
            runAffinity = { error("affinity should not be called") },
            onReauth = { error("onReauth should not be called") },
        )
        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)
            vm.onIsbnSubmitted(isbn13)
            var s = awaitItem()
            while (s is ScanUiState.Working) s = awaitItem()
            assertThat(s).isEqualTo(ScanUiState.NotFound)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `valid isbn with lookup hit and affinity ok yields Result with affinity`() = runTest {
        var sentBody: AffinityRequestBody? = null
        val vm = ScanViewModel(
            lookup = { bundle },
            runAffinity = { body -> sentBody = body; affinity },
            onReauth = { error("onReauth should not be called") },
        )
        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)
            vm.onIsbnSubmitted(isbn13)
            var s = awaitItem()
            while (s is ScanUiState.Working) s = awaitItem()
            assertThat(s).isInstanceOf(ScanUiState.Result::class.java)
            val result = s as ScanUiState.Result
            assertThat(result.bundle).isEqualTo(bundle)
            assertThat(result.affinity).isEqualTo(affinity)
            assertThat(result.affinityUnavailable).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
        // Identity is built from the canonical ISBN-13.
        assertThat(sentBody!!.identity.isbn).isEqualTo(isbn13)
        assertThat(sentBody!!.identity.metadataId).isEqualTo("isbn:$isbn13")
        assertThat(sentBody!!.bundle).isEqualTo(bundle)
    }

    @Test fun `affinity 404 yields Result with affinity null and unavailable true`() = runTest {
        val vm = ScanViewModel(
            lookup = { bundle },
            runAffinity = { throw LibraryHttpException(404, "not found") },
            onReauth = { error("onReauth should not be called") },
        )
        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)
            vm.onIsbnSubmitted(isbn13)
            var s = awaitItem()
            while (s is ScanUiState.Working) s = awaitItem()
            assertThat(s).isInstanceOf(ScanUiState.Result::class.java)
            val result = s as ScanUiState.Result
            assertThat(result.bundle).isEqualTo(bundle)
            assertThat(result.affinity).isNull()
            assertThat(result.affinityUnavailable).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `affinity code 0 (server unreachable) yields Result with affinity null and unavailable true`() = runTest {
        val vm = ScanViewModel(
            lookup = { bundle },
            runAffinity = { throw LibraryHttpException(0, "baseUrl not configured") },
            onReauth = { error("onReauth should not be called") },
        )
        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)
            vm.onIsbnSubmitted(isbn13)
            var s = awaitItem()
            while (s is ScanUiState.Working) s = awaitItem()
            assertThat(s).isInstanceOf(ScanUiState.Result::class.java)
            val result = s as ScanUiState.Result
            assertThat(result.bundle).isEqualTo(bundle)
            assertThat(result.affinity).isNull()
            assertThat(result.affinityUnavailable).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `affinity 401 invokes onReauth and lands on ReauthRequired not Working`() = runTest {
        var reauthCalls = 0
        val vm = ScanViewModel(
            lookup = { bundle },
            runAffinity = { throw LibraryHttpException(401, "unauthorized") },
            onReauth = { reauthCalls++ },
        )
        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)
            vm.onIsbnSubmitted(isbn13)
            var s = awaitItem()
            while (s is ScanUiState.Working) s = awaitItem()
            // Must NOT be left wedged on the Working spinner; must be a
            // recoverable terminal state.
            assertThat(s).isEqualTo(ScanUiState.ReauthRequired)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(reauthCalls).isEqualTo(1)
    }

    @Test fun `affinity other error yields Failed`() = runTest {
        val vm = ScanViewModel(
            lookup = { bundle },
            runAffinity = { throw LibraryHttpException(500, "boom") },
            onReauth = { error("onReauth should not be called") },
        )
        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)
            vm.onIsbnSubmitted(isbn13)
            var s = awaitItem()
            while (s is ScanUiState.Working) s = awaitItem()
            // In the app's words, never the exception's.
            assertThat(s).isEqualTo(ScanUiState.Failed(uiText(R.string.onboarding_server_error_try_again_later, 500)))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `non-library throwable yields Failed`() = runTest {
        val vm = ScanViewModel(
            lookup = { bundle },
            runAffinity = { throw RuntimeException("network down") },
            onReauth = { error("onReauth should not be called") },
        )
        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)
            vm.onIsbnSubmitted(isbn13)
            var s = awaitItem()
            while (s is ScanUiState.Working) s = awaitItem()
            assertThat(s).isInstanceOf(ScanUiState.Failed::class.java)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * Regression: a slow, superseded scan must never clobber a newer scan's
     * terminal state. Scan A suspends inside runAffinity; scan B is submitted
     * and succeeds; then A's gate is released late. The generation guard +
     * CancellationException rethrow drop A's stale write and B's Result stands.
     *
     * [lookup] hops through the real [Dispatchers.IO] (see [ScanViewModel]), so
     * we must NOT assume A parks on its gate before B is submitted — that race
     * used to make this test flaky (if B lands first it cancels A before A ever
     * calls runAffinity, and then B itself becomes call #1 and parks). Instead A
     * signals [aReachedAffinity] the moment it enters runAffinity, and the test
     * awaits that signal before submitting B — deterministic regardless of when
     * the IO hop lands.
     */
    @Test fun `stale scan does not clobber a newer scan's result`() = runTest {
        val aReachedAffinity = CompletableDeferred<Unit>()
        val gateA = CompletableDeferred<AffinityResponse>()
        var call = 0
        val vm = ScanViewModel(
            lookup = { bundle },
            runAffinity = {
                call++
                if (call == 1) {
                    aReachedAffinity.complete(Unit)
                    gateA.await()
                } else {
                    affinity
                }
            },
            onReauth = { error("onReauth should not be called") },
        )

        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)

            vm.onIsbnSubmitted(isbn13) // scan A — will park awaiting gateA
            // Block until A is provably the in-flight scan parked in runAffinity,
            // so submitting B can only ever supersede A (never the reverse).
            aReachedAffinity.await()

            var s = awaitItem()
            while (s is ScanUiState.Idle) s = awaitItem()
            assertThat(s).isEqualTo(ScanUiState.Working)

            vm.onIsbnSubmitted(isbn13) // scan B — cancels A, resolves immediately
            // B re-emits Working (dedup may collapse it) then a Result.
            var b = awaitItem()
            while (b is ScanUiState.Working) b = awaitItem()
            assertThat(b).isInstanceOf(ScanUiState.Result::class.java)
            assertThat((b as ScanUiState.Result).affinity).isEqualTo(affinity)

            // Release scan A with a late failure. A is superseded: its
            // CancellationException is rethrown and the generation guard drops
            // any write, so NO stale Failed must reach the screen.
            gateA.completeExceptionally(LibraryHttpException(500, "stale A"))
            expectNoEvents()
        }
    }

    /**
     * Regression: lookup() must run off the main thread. The production
     * OpenLibrary client does a blocking OkHttp call without hopping dispatchers
     * itself, so the VM must do the hop. We assert lookup observed a
     * Dispatchers.IO worker thread, not the test/main dispatcher.
     */
    @Test fun `lookup runs off the main thread`() = runTest {
        var lookupThread: String? = null
        val vm = ScanViewModel(
            lookup = { lookupThread = Thread.currentThread().name; bundle },
            runAffinity = { affinity },
            onReauth = { error("onReauth should not be called") },
        )
        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)
            vm.onIsbnSubmitted(isbn13)
            var s = awaitItem()
            while (s is ScanUiState.Working) s = awaitItem()
            assertThat(s).isInstanceOf(ScanUiState.Result::class.java)
            cancelAndIgnoreRemainingEvents()
        }
        // Dispatchers.IO worker threads are named "DefaultDispatcher-worker-*".
        assertThat(lookupThread).isNotNull()
        assertThat(lookupThread).contains("DefaultDispatcher-worker")
    }

    @Test fun `isbn-10 input is canonicalized to isbn-13`() = runTest {
        var sentBody: AffinityRequestBody? = null
        val vm = ScanViewModel(
            lookup = { bundle },
            runAffinity = { body -> sentBody = body; affinity },
            onReauth = { error("onReauth should not be called") },
        )
        vm.state.test {
            assertThat(awaitItem()).isEqualTo(ScanUiState.Idle)
            vm.onIsbnSubmitted(isbn10)
            var s = awaitItem()
            while (s is ScanUiState.Working) s = awaitItem()
            assertThat(s).isInstanceOf(ScanUiState.Result::class.java)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(sentBody!!.identity.isbn).isEqualTo(isbn13)
        assertThat(sentBody!!.identity.metadataId).isEqualTo("isbn:$isbn13")
    }

    @Test fun `an opened result leaves a scanner that is ready again`() = runTest {
        val vm = ScanViewModel(
            lookup = { bundle },
            runAffinity = { affinity },
            onReauth = { error("onReauth should not be called") },
        )
        repeat(2) {
            vm.onIsbnSubmitted(isbn13)
            vm.state.first { it is ScanUiState.Result }
            vm.onResultShown()
            assertThat(vm.state.value).isEqualTo(ScanUiState.Idle)
        }
    }

    @Test fun `each refused barcode re-arms the camera, even when the answer is the same`() {
        val vm = ScanViewModel(lookup = { null }, runAffinity = { affinity }, onReauth = {})
        val keys = List(2) {
            vm.onIsbnSubmitted("4006381333931")
            vm.attempts.value to vm.state.value
        }
        assertThat(keys.map { it.second }).containsExactly(ScanUiState.InvalidIsbn, ScanUiState.InvalidIsbn)
        assertThat(keys[0]).isNotEqualTo(keys[1])
    }

    @Test fun `an unreachable Open Library is not taken for an unknown book`() = runTest {
        val vm = ScanViewModel(
            lookup = { throw IOException("offline") },
            runAffinity = { error("affinity should not be called") },
            onReauth = { error("onReauth should not be called") },
        )
        vm.onIsbnSubmitted(isbn13)
        assertThat(vm.state.first { it != ScanUiState.Working })
            .isEqualTo(ScanUiState.Failed(uiText(R.string.scan_open_library_unreachable)))
    }

    @Test fun `a barcode held in view is let through once`() {
        var now = 0L
        val gate = DecodeGate { now }
        // Every miss opens the gate again while the camera still sees the book.
        fun seen(code: String) = gate.accepts(code).also { gate.open(); now += 500 }
        assertThat(List(10) { seen("book") }.count { it }).isEqualTo(1)
        assertThat(seen("other")).isTrue()
        now += DecodeGate.REPEAT_AFTER_MS
        assertThat(seen("other")).isTrue()

        gate.accepts("third")
        assertThat(gate.accepts("fourth")).isFalse()
    }
}
