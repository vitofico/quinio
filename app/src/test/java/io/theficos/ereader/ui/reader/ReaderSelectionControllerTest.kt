package io.theficos.ereader.ui.reader

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.view.ActionMode
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.widget.PopupMenu
import com.google.common.truth.Truth.assertThat
import io.theficos.quire.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ReaderSelectionControllerTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val menu = PopupMenu(activity, View(activity)).menu
    private val messages = mutableListOf<Int>()
    private var selected: String? = "a passage"
    private val navigator = detachedNavigator(Publication(Manifest(metadata = Metadata(),
        readingOrder = listOf(Link(Url("a.xhtml")!!, MediaType.XHTML)))))
    private val controller = ReaderSelectionController(activity, CoroutineScope(Dispatchers.Unconfined), { navigator },
        captureHighlight = { null }, onHighlight = {}, onMessage = messages::add, onSelectionChanged = {},
        bookTitle = "Book", bookAuthor = null,
        readSelection = { Locator(Url("a.xhtml")!!, MediaType.XHTML, text = Locator.Text(highlight = selected)) })
    private val mode = object : ActionMode() {
        var finished = 0
        override fun finish() { finished++ }
        override fun getMenu(): Menu = this@ReaderSelectionControllerTest.menu
        override fun setTitle(title: CharSequence?) = Unit
        override fun setTitle(resId: Int) = Unit
        override fun setSubtitle(subtitle: CharSequence?) = Unit
        override fun setSubtitle(resId: Int) = Unit
        override fun setCustomView(view: View?) = Unit
        override fun invalidate() = Unit
        override fun getTitle() = null
        override fun getSubtitle() = null
        override fun getCustomView() = null
        override fun getMenuInflater() = MenuInflater(activity)
    }

    private fun installed(name: String, isExported: Boolean = true) = ResolveInfo().apply {
        nonLocalizedLabel = name
        activityInfo = ActivityInfo().apply {
            packageName = "org.example.${name.lowercase()}"
            this.name = "$packageName.Open"
            nonLocalizedLabel = name
            exported = isExported
            applicationInfo = ApplicationInfo().also { it.packageName = packageName }
        }
    }

    private fun tap(title: String) =
        controller.onActionItemClicked(mode, (0 until menu.size()).map(menu::getItem).single { it.title.toString() == title })

    @Test fun `selected text can be shared or handed to another app, and only read there`() {
        @Suppress("DEPRECATION")
        shadowOf(activity.packageManager).setResolveInfosForIntent(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain"),
            listOf(installed("Translate"), installed("Hidden", isExported = false)))
        controller.onCreateActionMode(mode, menu)
        assertThat((0 until menu.size()).map { menu.getItem(it).title.toString() })
            .containsExactly("Highlight", "Copy as quote", "Copy", "Select all", "Share", "Translate").inOrder()

        assertThat(tap("Translate")).isTrue()
        val handed = shadowOf(activity).nextStartedActivity
        assertThat(handed.component?.className).isEqualTo("org.example.translate.Open")
        assertThat(handed.getStringExtra(Intent.EXTRA_PROCESS_TEXT)).isEqualTo("a passage")
        assertThat(handed.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)).isTrue()

        assertThat(tap("Share")).isTrue()
        @Suppress("DEPRECATION")
        val sent = shadowOf(activity).nextStartedActivity.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertThat(sent.getStringExtra(Intent.EXTRA_TEXT)).isEqualTo("a passage")
        assertThat(mode.finished).isEqualTo(2)

        selected = " "
        tap("Share")
        assertThat(messages).containsExactly(R.string.reader_text_send_failed)
    }
}
