package io.theficos.ereader.ui.reader

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ReadingExplorationTest {
    @Test fun `successive previews retain the original position until explicitly accepted or returned`() {
        val first = Locator(Url("first.xhtml")!!, MediaType.XHTML)
        val second = Locator(Url("second.xhtml")!!, MediaType.XHTML)
        val gate = ReadingExploration()
        assertThat(gate.active).isFalse()
        gate.begin(first)
        gate.begin(second)
        assertThat(gate.origin).isEqualTo(first)
        assertThat(gate.active).isTrue()
        gate.finish()
        assertThat(gate.active).isFalse()
        gate.begin(second)
        assertThat(gate.origin).isEqualTo(second)
    }
}
