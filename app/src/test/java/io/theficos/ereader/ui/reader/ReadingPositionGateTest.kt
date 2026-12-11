package io.theficos.ereader.ui.reader

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReadingPositionGateTest {
    @Test fun `rotation during a highlight jump stays blocked until both transitions finish`() {
        val gate = ReadingPositionGate()
        gate.hold(ReadingPositionGate.Hold.HIGHLIGHT)
        gate.hold(ReadingPositionGate.Hold.LAYOUT)
        gate.release(ReadingPositionGate.Hold.HIGHLIGHT)
        assertThat(gate.mayPublish).isFalse()
        gate.release(ReadingPositionGate.Hold.LAYOUT)
        assertThat(gate.mayPublish).isTrue()
    }
    @Test fun `failed restore remains blocked after exploratory reading ends`() {
        val gate = ReadingPositionGate()
        gate.hold(ReadingPositionGate.Hold.EXPLORATION)
        gate.hold(ReadingPositionGate.Hold.LAYOUT)
        gate.release(ReadingPositionGate.Hold.EXPLORATION)
        assertThat(gate.mayPublish).isFalse()
        gate.release(ReadingPositionGate.Hold.LAYOUT)
        assertThat(gate.mayPublish).isTrue()
    }
    @Test fun `manual seek releasing reflow cannot bless a highlight whose rollback is still pending`() {
        val gate = ReadingPositionGate()
        gate.hold(ReadingPositionGate.Hold.LAYOUT)
        gate.hold(ReadingPositionGate.Hold.HIGHLIGHT)
        gate.release(ReadingPositionGate.Hold.LAYOUT)
        assertThat(gate.mayPublish).isFalse()
        gate.release(ReadingPositionGate.Hold.HIGHLIGHT)
        assertThat(gate.mayPublish).isTrue()
    }
}
