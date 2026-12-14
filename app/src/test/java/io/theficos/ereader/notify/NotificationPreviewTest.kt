package io.theficos.ereader.notify

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.auth.SavedCatalog
import io.theficos.ereader.data.opds.OpdsPublication
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class NotificationPreviewTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    @Before fun setup() {
        context.getSharedPreferences("notification_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        manager.cancelAll()
    }

    @Test fun `default generic alerts reveal neither book nor catalog names and retain destinations`() {
        Notifier.showNewBooks(context, SavedCatalog("catalog", "Private catalog", null),
            listOf(OpdsPublication("Private title", null, "", null)))
        Notifier.showReminder(context, 42, "Private title")
        val notifications = shadowOf(manager).allNotifications
        assertThat(notifications).hasSize(2)
        for (notification in notifications) {
            assertThat(notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()).doesNotContain("Private")
            assertThat(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).doesNotContain("Private")
            assertThat(notification.visibility).isEqualTo(Notification.VISIBILITY_PRIVATE)
            assertThat(notification.publicVersion).isNotNull()
            assertThat(notification.contentIntent).isNotNull()
        }
        val reminder = notifications.first { shadowOf(it.contentIntent).savedIntent.data.toString().contains("reminder") }
        assertThat(shadowOf(reminder.contentIntent).savedIntent.openRequest(context)).isEqualTo(OpenRequest.Book(42))
    }

    @Test fun `title preference persists but lock screen stays generic`() {
        NotificationPreferencesStore(context).setTitlePreviews(true)
        assertThat(NotificationPreferencesStore(context).settings.value.titlePreviews).isTrue()
        Notifier.showReminder(context, 42, "Private title")
        val reminder = shadowOf(manager).allNotifications.single()
        assertThat(reminder.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).contains("Private title")
        assertThat(reminder.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).doesNotContain("Private title")
    }

    @Test fun readyAlertsRespectOptInAndOpenTheRightDestination() {
        Notifier.showConversionReady(context, 42, "Private PDF")
        assertThat(shadowOf(manager).allNotifications).isEmpty()
        NotificationPreferencesStore(context).setNewBooks(true)
        Notifier.showQueueReady(context, 42, "Private book")
        Notifier.showConversionReady(context, 42, "Private PDF")
        val notices = shadowOf(manager).allNotifications
        assertThat(notices.map { shadowOf(it.contentIntent).savedIntent.openRequest(context) })
            .containsExactly(OpenRequest.Queue, OpenRequest.Book(42))
        for (notice in notices) {
            assertThat(notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString()).doesNotContain("Private")
        }
    }
}
