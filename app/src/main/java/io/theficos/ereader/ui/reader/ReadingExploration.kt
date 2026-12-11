package io.theficos.ereader.ui.reader

import org.readium.r2.shared.publication.Locator

/** An exploratory destination never becomes reading progress until the reader accepts it. */
internal class ReadingExploration(private val gate: ReadingPositionGate = ReadingPositionGate()) {
    var origin: Locator? = null
        private set
    val active: Boolean get() = origin != null
    fun begin(at: Locator) { if (origin == null) origin = at; gate.hold(ReadingPositionGate.Hold.EXPLORATION) }
    fun finish() { origin = null; gate.release(ReadingPositionGate.Hold.EXPLORATION) }
}
