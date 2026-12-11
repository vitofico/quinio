package io.theficos.ereader.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EditionTypographyStoreTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("edition-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test fun `only changed typography overrides the defaults and editions remain independent`() {
        val store = EditionTypographyStore(prefs)
        val defaults = ReaderPreferences()
        store.enable("a")
        store.update("a", defaults, defaults.copy(fontScale = 1.8))
        val nextDefaults = defaults.copy(lineSpacing = 1.7, theme = ReaderTheme.DARK, tapNavigationEnabled = false)
        assertThat(store.effective("a", nextDefaults)).isEqualTo(nextDefaults.copy(fontScale = 1.8))
        assertThat(store.effective("b", nextDefaults)).isEqualTo(nextDefaults)
        assertThat(EditionTypographyStore(prefs).effective("a", nextDefaults)).isEqualTo(nextDefaults.copy(fontScale = 1.8))
        store.reset("a")
        assertThat(store.enabled("a")).isFalse()
        assertThat(store.effective("a", nextDefaults)).isEqualTo(nextDefaults)
    }

    @Test fun `explicit book default indent remains null after restart and corrupted settings fail safely`() {
        val store = EditionTypographyStore(prefs)
        val defaults = ReaderPreferences(paragraphIndent = 2.0)
        store.enable("a")
        store.update("a", defaults, defaults.copy(paragraphIndent = null))
        assertThat(EditionTypographyStore(prefs).effective("a", defaults).paragraphIndent).isNull()
        prefs.edit().putString("a", "{broken").commit()
        assertThat(store.effective("a", defaults)).isEqualTo(defaults)
    }
}
