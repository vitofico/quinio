package io.theficos.ereader.ui

import com.google.common.truth.Truth.assertWithMessage
import io.theficos.ereader.data.ai.AiHttpException
import io.theficos.ereader.data.library.LibraryHttpException
import io.theficos.ereader.data.opds.OpdsHttpException
import io.theficos.ereader.data.opds.OpdsTooLargeException
import io.theficos.quire.R
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class FailureMessageTest {
    @Test fun `each failure is told in the app's own words`() {
        val raw = "raw text naming quinio.example"
        for ((error, message) in listOf(
            AiHttpException(401, raw) to uiText(R.string.quire_account_expired),
            LibraryHttpException(503, raw) to uiText(R.string.onboarding_server_error_try_again_later, 503),
            AiHttpException(404, raw) to uiText(R.string.error_server_answer, 404),
            OpdsHttpException(401, raw) to uiText(R.string.error_catalog_login, 401),
            OpdsHttpException(403, raw) to uiText(R.string.error_catalog_login, 403),
            OpdsHttpException(404, raw) to uiText(R.string.error_catalog_not_found),
            OpdsHttpException(502, raw) to uiText(R.string.onboarding_server_error_try_again_later, 502),
            OpdsTooLargeException() to uiText(R.string.error_catalog_too_large),
            UnknownHostException(raw) to uiText(R.string.onboarding_we_couldn_t_resolve_that_hostname_check),
            ConnectException(raw) to uiText(R.string.onboarding_the_server_refused_the_connection_is_it),
            SocketTimeoutException(raw) to uiText(R.string.onboarding_the_server_didn_t_respond_in_time),
            SSLHandshakeException(raw) to uiText(R.string.error_tls),
            IOException(raw) to uiText(R.string.common_network_error),
            IllegalStateException(raw) to uiText(R.string.common_something_went_wrong_2),
        )) assertWithMessage(error.toString()).that(failureMessage(error)).isEqualTo(message)
    }
}
