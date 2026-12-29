package io.theficos.ereader.ui.settings

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.notify.DoNotDisturb
import io.theficos.ereader.notify.NotificationFeatures
import io.theficos.ereader.notify.NotificationPreferencesStore
import io.theficos.ereader.notify.Notifier
import io.theficos.ereader.notify.QuietSafetyNet
import io.theficos.ereader.notify.QuietWhileReading
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en")
class NotificationsSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())

    @After fun tearDown() = scope.cancel()

    @Test fun `only the notification blocked in Android says so, and leads to its own settings`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(Notifier.CHANNEL_NEW_BOOKS, "New books", NotificationManager.IMPORTANCE_DEFAULT))
        manager.createNotificationChannel(
            NotificationChannel(Notifier.CHANNEL_REMINDER, "Reminder", NotificationManager.IMPORTANCE_NONE))
        val store = NotificationPreferencesStore(app).apply { setNewBooks(true); setReminder(true) }
        val quiet = QuietWhileReading(NoDnd, store, NoSafetyNet)
        val features = NotificationFeatures(app, store, quiet, MutableStateFlow(emptyList()), scope)
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { NotificationsSettings(features, emptyMap()) } }

        compose.onAllNodesWithText("Blocked in Android settings", substring = true).assertCountEquals(1)
        compose.onNodeWithText("Open settings").performScrollTo().performClick()
        val opened = shadowOf(app).nextStartedActivity
        assertThat(opened.action).isEqualTo(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        assertThat(opened.getStringExtra(Settings.EXTRA_CHANNEL_ID)).isEqualTo(Notifier.CHANNEL_REMINDER)
    }

    private object NoDnd : DoNotDisturb {
        override val supported = false
        override val accessGranted = false
        override fun setRuleActive(active: Boolean) = Unit
        override fun removeRule() = Unit
    }

    private object NoSafetyNet : QuietSafetyNet {
        override fun arm() = Unit
        override fun rearm() = Unit
        override fun cancel() = Unit
    }
}
