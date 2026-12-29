package io.theficos.ereader.ui.components

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import coil.request.CachePolicy
import coil.request.SuccessResult
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CatalogCoverRequestTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private lateinit var loader: ImageLoader

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // The loader takes its Main dispatcher when it is built.
        loader = ImageLoader(context)
        val image = ByteArrayOutputStream().also {
            Bitmap.createBitmap(4, 6, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(image))
        }
        server.start()
    }

    @After fun tearDown() {
        loader.shutdown()
        server.shutdown()
        Dispatchers.resetMain()
    }

    @Test fun `a cover is fetched once per catalog login and never for another one`() = runTest {
        val url = server.url("/cover/1").toString()
        suspend fun show(scope: String?) =
            assertThat(loader.execute(catalogCover(context, url, scope))).isInstanceOf(SuccessResult::class.java)

        val first = catalogCoverScope("reader", "login-one")
        show(first)
        show(first)
        assertThat(server.requestCount).isEqualTo(1)
        show(catalogCoverScope("reader", "login-two"))
        assertThat(server.requestCount).isEqualTo(2)
        show(catalogCoverScope("someone else", "login-one"))
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test fun `without an account or a login no cover is kept, and never on disk`() {
        assertThat(catalogCoverScope("", "login")).isNull()
        assertThat(catalogCoverScope("reader", null)).isNull()
        assertThat(catalogCover(context, "https://books.example/1", null).memoryCachePolicy).isEqualTo(CachePolicy.DISABLED)
        assertThat(catalogCover(context, "https://books.example/1", "scope").diskCachePolicy).isEqualTo(CachePolicy.DISABLED)
    }
}
