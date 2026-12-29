package io.theficos.ereader.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.theficos.ereader.ui.components.QuireCard
import io.theficos.ereader.ui.components.readableWidth
import io.theficos.quire.R

internal enum class SettingsPage(val title: Int, val hint: Int, val icon: ImageVector) {
    APPEARANCE(R.string.settings_appearance, R.string.settings_appearance_hint, Icons.Outlined.Palette),
    READER(R.string.settings_reader, R.string.settings_reader_hint, Icons.Outlined.TextFields),
    HABITS(R.string.settings_habits, R.string.settings_habits_hint, Icons.Outlined.TrackChanges),
    ACCOUNT(R.string.quire_account_title, R.string.settings_account_hint, Icons.Outlined.Person),
    SYNC(R.string.common_sync, R.string.settings_sync_hint, Icons.Outlined.Sync),
    CATALOGS(R.string.catalogs_title, R.string.settings_catalogs_hint, Icons.Outlined.CollectionsBookmark),
    DOWNLOADS(R.string.settings_downloads, R.string.settings_downloads_hint, Icons.Outlined.Download),
    AI(R.string.common_ai_features, R.string.settings_ai_hint, Icons.Outlined.AutoAwesome),
    ABOUT(R.string.common_about, R.string.settings_about_hint, Icons.Outlined.Info),
}

@Composable
internal fun SettingsPages(
    hasUnreadUpdates: Boolean,
    onNavigateToWhatsNew: () -> Unit,
    requestedPage: SettingsPage?,
    onPageRequestHandled: () -> Unit,
    content: @Composable (SettingsPage) -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf(requestedPage) }
    val indexScroll = rememberScrollState()
    LaunchedEffect(requestedPage) {
        if (requestedPage != null) {
            selected = requestedPage
            onPageRequestHandled()
        }
    }
    BackHandler(enabled = selected != null) { selected = null }
    val page = selected
    if (page == null) {
        Column(
            Modifier.fillMaxSize().verticalScroll(indexScroll).readableWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.common_settings), modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.displaySmall)
            WhatsNewSettingsRow(hasUnreadUpdates, onNavigateToWhatsNew)
            SettingsPage.entries.chunked(3).forEach { group ->
                QuireCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
                    Column {
                        group.forEachIndexed { index, destination ->
                            if (index > 0) HorizontalDivider(Modifier.padding(start = 52.dp, end = 16.dp))
                            Row(
                                Modifier.fillMaxWidth().clickable(role = Role.Button) { selected = destination }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(destination.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(stringResource(destination.title), style = MaterialTheme.typography.titleMedium)
                                    Text(stringResource(destination.hint), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    } else key(page) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { selected = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                }
                Text(stringResource(page.title), style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() })
            }
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).readableWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                content(page)
            }
        }
    }
}
