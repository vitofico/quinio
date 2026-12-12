package io.theficos.ereader.ui

import android.content.Context
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import io.theficos.ereader.domain.restore.RestoreSummary
import io.theficos.quire.R

internal suspend fun SnackbarHostState.showRestoreResult(
    context: Context,
    summary: RestoreSummary,
    retry: () -> Unit,
    signIn: () -> Unit,
) {
    val message = when {
        summary.signInRequired -> context.getString(R.string.restore_sign_in)
        summary.progressFailed -> context.getString(R.string.restore_progress_failed)
        summary.editionMismatch > 0 -> context.getString(R.string.restore_edition_changed, summary.editionMismatch)
        summary.failed > 0 -> context.getString(R.string.restore_partial, summary.downloaded, summary.requested, summary.failed)
        else -> context.getString(R.string.restore_complete, summary.downloaded, summary.requested)
    }
    val action = when {
        summary.signInRequired -> R.string.common_sign_in
        summary.progressFailed || summary.failed > 0 -> R.string.common_retry
        else -> null
    }
    if (showSnackbar(message, action?.let { context.getString(it) }, duration = SnackbarDuration.Long) ==
        SnackbarResult.ActionPerformed) {
        if (summary.signInRequired) signIn() else retry()
    }
}
