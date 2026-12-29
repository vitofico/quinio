package io.theficos.ereader.reader

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.core.model.Progress
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProgressTrackerTest {

    private fun locatorAt(href: String, totalProgression: Double, progression: Double = totalProgression): Locator =
        Locator(
            href = Url(href)!!,
            mediaType = MediaType.XHTML,
            locations = Locator.Locations(
                progression = progression,
                totalProgression = totalProgression,
            ),
        )

    private fun newTracker(
        saved: MutableList<Progress>,
        scope: kotlinx.coroutines.CoroutineScope,
        nowProvider: () -> Long,
    ) = ProgressTracker(
        save = { saved += it },
        scope = scope,
        nowMs = nowProvider,
    )

    @Test fun `debounces saves to one per second`() = runTest(UnconfinedTestDispatcher()) {
        val saved = mutableListOf<Progress>()
        val locators = MutableSharedFlow<Locator>(extraBufferCapacity = 16)
        val tracker = newTracker(saved, backgroundScope) { testScheduler.currentTime }
        tracker.attach(documentId = 1L, locatorUpdates = locators, lastSpineHref = null, initialFinishedAt = null)

        repeat(5) { locators.tryEmit(locatorAt("/ch1", 0.10 + it * 0.01)) }
        runCurrent()
        advanceTimeBy(50)
        assertThat(saved).isEmpty()

        advanceTimeBy(1_000)
        assertThat(saved).hasSize(1)
        assertThat(saved.last().percent).isWithin(0.001).of(0.14)
    }

    @Test fun `retains progress and original timestamp when adding a verified anchor`() = runTest(UnconfinedTestDispatcher()) {
        val saved = mutableListOf<Progress>()
        val locators = MutableSharedFlow<Locator>(extraBufferCapacity = 16)
        val live = locatorAt("/ch1", 0.6, 0.7)
        val anchor = live.copy(
            text = Locator.Text(highlight = "Repeated phrase"),
            locations = Locator.Locations(otherLocations = mapOf(
                "cssSelector" to "body > p:nth-of-type(2)",
                "quireDomRange" to "structural viewport",
            )),
        )
        val tracker = ProgressTracker(
            save = { saved += it }, scope = backgroundScope,
            nowMs = { testScheduler.currentTime },
            observeAnchor = { delay(400); anchor },
        )
        tracker.attach(1L, locators, null, null)
        advanceTimeBy(20)
        locators.tryEmit(live)
        advanceTimeBy(1_001)

        val record = saved.single()
        val locator = ProgressTracker.parseOrNull(record.locator)!!
        assertThat(record.updatedAt).isEqualTo(20)
        assertThat(record.percent).isEqualTo(0.6)
        assertThat(locator.locations.progression).isEqualTo(0.7)
        assertThat(locator.locations.otherLocations).containsEntry("quireDomRange", "structural viewport")
        assertThat(locator.text).isEqualTo(anchor.text)
    }

    @Test fun `late observations cannot overwrite a different queued page`() = runTest(UnconfinedTestDispatcher()) {
        val saved = mutableListOf<Progress>()
        val locators = MutableSharedFlow<Locator>(extraBufferCapacity = 16)
        val old = locatorAt("/ch1", 0.3)
        val newer = locatorAt("/ch1", 0.5)
        val tracker = ProgressTracker(
            save = { saved += it }, scope = backgroundScope,
            nowMs = { testScheduler.currentTime },
            observeAnchor = { locator ->
                if (locator != old) null else withContext(NonCancellable) {
                    delay(500)
                    old.copy(text = Locator.Text(highlight = "Earlier page"))
                }
            },
        )
        tracker.attach(1L, locators, null, null)
        locators.tryEmit(old)
        advanceTimeBy(100)
        locators.tryEmit(newer)
        advanceTimeBy(1_001)

        val record = saved.single()
        assertThat(record.updatedAt).isEqualTo(100)
        assertThat(record.percent).isEqualTo(0.5)
        assertThat(record.locator).doesNotContain("Earlier page")
    }

    @Test fun `flushes immediately on detach`() = runTest(UnconfinedTestDispatcher()) {
        val saved = mutableListOf<Progress>()
        val locators = MutableSharedFlow<Locator>(extraBufferCapacity = 16)
        val tracker = newTracker(saved, backgroundScope) { testScheduler.currentTime }
        tracker.attach(documentId = 1L, locatorUpdates = locators, lastSpineHref = null, initialFinishedAt = null)
        locators.tryEmit(locatorAt("/ch1", 0.5))
        runCurrent()
        tracker.detach()
        assertThat(saved).hasSize(1)
        assertThat(saved.first().locator).contains("/ch1")
        assertThat(saved.first().percent).isEqualTo(0.5)
        assertThat(saved.first().finishedAt).isNull()
    }

    @Test fun `marks finished when totalProgression crosses 0_98`() = runTest(UnconfinedTestDispatcher()) {
        val saved = mutableListOf<Progress>()
        val locators = MutableSharedFlow<Locator>(extraBufferCapacity = 16)
        val tracker = newTracker(saved, backgroundScope) { testScheduler.currentTime }
        tracker.attach(documentId = 1L, locatorUpdates = locators, lastSpineHref = null, initialFinishedAt = null)
        locators.tryEmit(locatorAt("/ch9", 0.985))
        runCurrent()
        advanceTimeBy(1_100)
        assertThat(saved).hasSize(1)
        assertThat(saved.last().finishedAt).isNotNull()
    }

    @Test fun `does not mark finished below threshold and away from last spine`() = runTest(UnconfinedTestDispatcher()) {
        val saved = mutableListOf<Progress>()
        val locators = MutableSharedFlow<Locator>(extraBufferCapacity = 16)
        val tracker = newTracker(saved, backgroundScope) { testScheduler.currentTime }
        tracker.attach(documentId = 1L, locatorUpdates = locators, lastSpineHref = Url("/ch9")!!, initialFinishedAt = null)
        locators.tryEmit(locatorAt("/ch5", 0.40))
        runCurrent()
        advanceTimeBy(1_100)
        assertThat(saved).hasSize(1)
        assertThat(saved.last().finishedAt).isNull()
    }

    @Test fun `marks finished when at last spine and progression at end`() = runTest(UnconfinedTestDispatcher()) {
        val saved = mutableListOf<Progress>()
        val locators = MutableSharedFlow<Locator>(extraBufferCapacity = 16)
        val tracker = newTracker(saved, backgroundScope) { testScheduler.currentTime }
        tracker.attach(documentId = 1L, locatorUpdates = locators, lastSpineHref = Url("/ch9")!!, initialFinishedAt = null)
        // totalProgression below threshold but we're at last spine and end-of-resource
        locators.tryEmit(locatorAt("/ch9", totalProgression = 0.92, progression = 0.995))
        runCurrent()
        advanceTimeBy(1_100)
        assertThat(saved).hasSize(1)
        assertThat(saved.last().finishedAt).isNotNull()
    }

    @Test fun `finishedAt is sticky once set`() = runTest(UnconfinedTestDispatcher()) {
        val saved = mutableListOf<Progress>()
        val locators = MutableSharedFlow<Locator>(extraBufferCapacity = 16)
        val tracker = newTracker(saved, backgroundScope) { testScheduler.currentTime }
        tracker.attach(documentId = 1L, locatorUpdates = locators, lastSpineHref = null, initialFinishedAt = 4242L)
        locators.tryEmit(locatorAt("/ch1", 0.10))
        runCurrent()
        advanceTimeBy(1_100)
        assertThat(saved).hasSize(1)
        assertThat(saved.last().finishedAt).isEqualTo(4242L)
    }

    @Test fun `pause before debounce commits and enqueues after the screen dies`() = runTest {
        val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val log = mutableListOf<String>()
        val tracker = ProgressTracker(
            save = { log += "save ${it.percent}" }, scope = screen, writeScope = backgroundScope,
            afterCommit = { log += "sync" },
        )
        tracker.attach(1, lastSpineHref = null, initialFinishedAt = null)
        tracker.record(locatorAt("/ch1", 0.2))
        advanceTimeBy(100)
        tracker.flushForSync()
        screen.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        tracker.detach()
        runCurrent()
        assertThat(log).containsExactly("save 0.2", "sync").inOrder()
    }

    @Test fun `a delayed write cannot lose a later turn on disposal or a transient error`() = runTest {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        var fail = true
        val log = mutableListOf<String>()
        val tracker = ProgressTracker(
            save = {
                release.await()
                if (it.percent == 0.25 && fail) { fail = false; error("try again") }
                log += "save ${it.percent}"
            }, scope = backgroundScope, afterCommit = { log += "sync" },
        )
        tracker.attach(1, lastSpineHref = null, initialFinishedAt = null)
        tracker.record(locatorAt("/ch1", 0.5))
        advanceTimeBy(1100)
        tracker.record(locatorAt("/ch1", 0.25))
        tracker.detach()
        runCurrent()
        assertThat(log).isEmpty()
        release.complete(Unit)
        advanceTimeBy(400)
        runCurrent()
        assertThat(log).containsExactly("save 0.5", "save 0.25", "sync").inOrder()
    }

    @Test fun `arriving at the end by a jump is saved but only reading on there finishes the book`() = runTest(UnconfinedTestDispatcher()) {
        val saved = mutableListOf<Progress>()
        val tracker = newTracker(saved, backgroundScope) { testScheduler.currentTime }
        tracker.attach(documentId = 1L, lastSpineHref = null, initialFinishedAt = null)
        val end = locatorAt("/ch9", 0.99)

        tracker.record(end, jump = true)
        advanceTimeBy(1_001)
        assertThat(saved.single().percent).isWithin(0.001).of(0.99)
        assertThat(saved.single().finishedAt).isNull()
        assertThat(tracker.wouldFinish(end)).isTrue()

        tracker.record(end)
        advanceTimeBy(1_001)
        assertThat(saved.last().finishedAt).isNotNull()
        assertThat(tracker.wouldFinish(end)).isFalse()
    }
}
