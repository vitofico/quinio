package io.theficos.ereader.ui

import android.util.Log
import io.theficos.ereader.data.ai.AiHttpException
import io.theficos.ereader.data.library.LibraryHttpException
import io.theficos.ereader.data.opds.OpdsHttpException
import io.theficos.ereader.data.opds.OpdsTooLargeException
import io.theficos.ereader.data.opds.cleartextBlockedMessage
import io.theficos.quire.R
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * What the reader is told when a request to the Quinio server or a catalog failed. The exception's own text
 * goes to the log only: it is English and may hold an address or a page body.
 */
fun failureMessage(error: Throwable): UiText {
    Log.w("QuinioFailure", "request failed", error)
    if (error is OpdsHttpException) when (error.code) {
        401, 403 -> return uiText(R.string.error_catalog_login, error.code)
        404 -> return uiText(R.string.error_catalog_not_found)
    }
    val code = when (error) {
        is OpdsHttpException -> error.code
        is AiHttpException -> error.code
        is LibraryHttpException -> error.code
        else -> null
    }
    return when {
        error is OpdsTooLargeException -> uiText(R.string.error_catalog_too_large)
        code == 401 -> uiText(R.string.quire_account_expired)
        code in 500..599 -> uiText(R.string.onboarding_server_error_try_again_later, code!!)
        code != null -> uiText(R.string.error_server_answer, code)
        cleartextBlockedMessage(error) != null -> uiText(R.string.error_cleartext_blocked)
        error is SSLException -> uiText(R.string.error_tls)
        error is UnknownHostException -> uiText(R.string.onboarding_we_couldn_t_resolve_that_hostname_check)
        error is ConnectException -> uiText(R.string.onboarding_the_server_refused_the_connection_is_it)
        error is InterruptedIOException -> uiText(R.string.onboarding_the_server_didn_t_respond_in_time)
        error is IOException -> uiText(R.string.common_network_error)
        else -> uiText(R.string.common_something_went_wrong_2)
    }
}
