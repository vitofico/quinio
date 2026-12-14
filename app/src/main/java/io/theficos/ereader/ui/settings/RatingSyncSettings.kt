package io.theficos.ereader.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.theficos.ereader.taste.RatingSyncStatus
import io.theficos.quire.R

@Composable
internal fun RatingSyncControls(enabled: Boolean, status: RatingSyncStatus, toggle: (Boolean) -> Unit, retry: () -> Unit) {
    if (status == RatingSyncStatus.UNAVAILABLE) {
        Text(stringResource(R.string.taste_local))
        return
    }
    SettingsSwitchRow(
        title = stringResource(R.string.taste_sync),
        description = stringResource(R.string.taste_sync_hint),
        checked = enabled, onCheckedChange = toggle,
    )
    when (status) {
        RatingSyncStatus.SYNCING -> Text(stringResource(R.string.common_syncing))
        RatingSyncStatus.SYNCED -> Text(stringResource(R.string.taste_synced))
        RatingSyncStatus.FAILED -> {
            Text(stringResource(R.string.common_sync_failed), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = retry) { Text(stringResource(R.string.common_retry)) }
        }
        else -> Unit
    }
}
