package io.theficos.ereader.ui.scan

import android.Manifest
import android.app.Application
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en")
class ScanScreenComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val lookedUp = mutableListOf<String>()
    private var asked = 0

    /** A camera that never starts, or that [failed]. */
    private class Camera(private val failed: Boolean) :
        FutureTask<ProcessCameraProvider>({ error("Not run") }), ListenableFuture<ProcessCameraProvider> {
        override fun get(): ProcessCameraProvider = throw ExecutionException(IllegalStateException("No camera"))
        override fun addListener(listener: Runnable, executor: Executor) { if (failed) executor.execute(listener) }
    }

    private fun show(failed: Boolean = false) {
        val refusing = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    asked++
                    @Suppress("UNCHECKED_CAST")
                    dispatchResult(requestCode, false as O)
                }
            }
        }
        val viewModel = ScanViewModel(
            lookup = { synchronized(lookedUp) { lookedUp += it }; null },
            runAffinity = { error("No book to score") }, onReauth = {},
        )
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides refusing) {
                ScanScreen(viewModel, onResult = {}, onBack = {}, cameraProvider = { Camera(failed) })
            }
        }
    }

    private val denied = "Camera permission denied. Enter the ISBN below, or allow the camera to scan the barcode."
    private val unavailable = "Camera unavailable. Enter the ISBN below."

    @Test fun `a refused camera can be allowed from the page`() {
        val permissions = shadowOf(app.packageManager)
        show()
        compose.onNodeWithText(denied).assertIsDisplayed()
        assertThat(asked).isEqualTo(1)

        permissions.setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, true)
        compose.onNodeWithText("Allow camera").performClick()
        compose.runOnIdle { assertThat(asked).isEqualTo(2) }

        permissions.setShouldShowRequestPermissionRationale(Manifest.permission.CAMERA, false)
        compose.onNodeWithText("Allow camera").performClick()
        compose.runOnIdle {
            assertThat(asked).isEqualTo(2)
            assertThat(shadowOf(app).nextStartedActivity.action).isEqualTo(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        }

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText(denied).assertDoesNotExist()
        compose.onNodeWithText(unavailable).assertDoesNotExist()
    }

    @Test fun `a camera that cannot start leaves the ISBN field and says so`() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        show(failed = true)
        compose.onNodeWithText(unavailable).assertIsDisplayed()
        compose.onNodeWithText("Allow camera").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun `an ISBN ending in X can be typed on a phone on its side`() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        show()
        compose.onNode(hasSetTextAction()).performScrollTo().assertIsDisplayed().performTextInput("ISBN 0-8044-2957-x")
        compose.onNodeWithText("Look up").performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { synchronized(lookedUp) { lookedUp.isNotEmpty() } }
        assertThat(lookedUp).containsExactly("9780804429573")
    }
}
