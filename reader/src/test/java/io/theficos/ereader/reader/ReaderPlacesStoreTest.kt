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
class ReaderPlacesStoreTest {
    @Test fun `named places persist independently by edition and account with stable rename and removal`() {
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("places-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = ReaderPlacesStore(prefs)
        (1..3).forEach { store.save("edition", "a", "Map $it", "locator-$it", "id-$it") }
        store.rename("edition", "a", "id-2", "References")
        assertThat(store.places("edition", "a")).hasSize(3)
        assertThat(store.places("edition", "b")).isEmpty()
        assertThat(store.places("other", "a")).isEmpty()
        val reloaded = ReaderPlacesStore(prefs)
        assertThat(reloaded.places("edition", "a").single { it.id == "id-2" }.name).isEqualTo("References")
        assertThat(reloaded.places("edition", "a").single { it.id == "id-2" }.locator).isEqualTo("locator-2")
        reloaded.remove("edition", "a", "id-2")
        assertThat(runCatching { reloaded.rename("edition", "a", "id-2", "Stale") }.isFailure).isTrue()
        assertThat(reloaded.places("edition", "a").map { it.id }).containsExactly("id-1", "id-3")
    }
}
