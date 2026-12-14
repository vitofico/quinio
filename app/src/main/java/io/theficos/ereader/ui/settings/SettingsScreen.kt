package io.theficos.ereader.ui.settings

import io.theficos.ereader.ui.showRestoreResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.data.ai.AiHealthResponse
import io.theficos.ereader.data.ai.RetrievalSourceHealth
import io.theficos.ereader.notify.NotificationFeatures
import io.theficos.ereader.reader.ReaderFontFamily
import io.theficos.ereader.reader.ReaderTheme
import io.theficos.ereader.ui.components.ArtworkBackground
import io.theficos.ereader.ui.components.QuireCard
import io.theficos.ereader.ui.components.RadioOptionRow
import io.theficos.ereader.ui.components.SectionLabel
import io.theficos.ereader.ui.stats.ClearStatisticsDialog
import io.theficos.ereader.ui.stats.ClearStatisticsError
import io.theficos.ereader.ui.stats.ActivitySyncSettings
import io.theficos.ereader.ui.stats.ReadingGoalSettings
import io.theficos.ereader.ui.stats.ReadingActivitySync
import io.theficos.ereader.taste.RatingStore
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.ui.displayLabel
import io.theficos.ereader.ui.onboarding.ConnectServerViewModel
import io.theficos.ereader.ui.onboarding.PairingQr
import io.theficos.ereader.ui.reader.displayLabel
import io.theficos.ereader.ui.theme.AppTheme
import io.theficos.ereader.ui.theme.BackgroundStyle
import io.theficos.ereader.ui.theme.Palette
import io.theficos.ereader.ui.theme.ThemeFamily
import io.theficos.ereader.ui.theme.ThemeMode
import io.theficos.ereader.ui.toneLabel
import io.theficos.quire.R
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Curated languages shown in the AI insight language dropdown. The server
 * accepts ANY ISO 639-1 code, and `auto` now writes each insight in the
 * book's own language (server `_resolve_response_language`), so this list only
 * needs to cover users who want to PIN a preferred language that differs from
 * the book. It is intentionally a curated subset of the most widely-spoken
 * languages rather than the full ISO 639-1 set — a plain, non-searchable
 * dropdown stops being usable much past ~20 entries. Every code here is also
 * one the server's auto-resolver understands, so explicit and auto stay
 * consistent. Labels are the native names so users in the target locale
 * recognize them even before the app itself is localized.
 */
private val LANGUAGE_OPTIONS: List<Pair<String, String>> = listOf(
    "auto" to "Auto",
    "en" to "English",
    "zh" to "中文",
    "hi" to "हिन्दी",
    "es" to "Español",
    "ar" to "العربية",
    "fr" to "Français",
    "pt" to "Português",
    "ru" to "Русский",
    "ja" to "日本語",
    "de" to "Deutsch",
    "ko" to "한국어",
    "it" to "Italiano",
    "tr" to "Türkçe",
    "pl" to "Polski",
    "nl" to "Nederlands",
    "uk" to "Українська",
    "sv" to "Svenska",
    "vi" to "Tiếng Việt",
    "id" to "Bahasa Indonesia",
)

@Composable
internal fun SettingsScreen(
    viewModel: SettingsViewModel,
    catalogsViewModel: CatalogsViewModel,
    contentPadding: PaddingValues,
    hasUnreadUpdates: Boolean,
    onNavigateToWhatsNew: () -> Unit,
    onNavigateToLicenses: () -> Unit = {},
    onQuireSignIn: () -> Unit = {},
    legacyMigration: ConnectServerViewModel.LegacyMigration = ConnectServerViewModel.LegacyMigration.UNKNOWN,
    notificationFeatures: NotificationFeatures,
    queueStore: QueueStore,
    ratingStore: RatingStore,
    activitySync: ReadingActivitySync,
    requestedPage: SettingsPage? = null,
    onPageRequestHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            val msg = when (event) {
                SettingsEvent.ProfileDeleted -> context.getString(R.string.common_reader_profile_deleted)
                is SettingsEvent.ProfileDeleteFailed ->
                    context.getString(R.string.settings_couldn_t_delete_reader_profile, event.message.asString(context))
                is SettingsEvent.RestoreFinished -> {
                    snackbarHostState.showRestoreResult(
                        context, event.summary, viewModel::restoreInProgressBooks, onQuireSignIn,
                    )
                    return@collect
                }
                is SettingsEvent.RestoreFailed -> context.getString(R.string.common_restore_failed, event.message)
            }
            snackbarHostState.showSnackbar(msg)
        }
    }

    Box(modifier = Modifier.fillMaxSize().padding(contentPadding)) {
        SettingsPages(hasUnreadUpdates, onNavigateToWhatsNew, requestedPage, onPageRequestHandled) { page ->
            when (page) {
                SettingsPage.APPEARANCE -> AppearancePage(viewModel)
                SettingsPage.READER -> ReaderPage(viewModel)
                SettingsPage.HABITS -> {
                    val catalogs by catalogsViewModel.catalogs.collectAsState()
                    ReadingStatsSettings(viewModel)
                    QuireCard(Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReadingGoalSettings()
                            val prompts by ratingStore.promptsEnabled.collectAsState()
                            SettingsSwitchRow(
                                title = stringResource(R.string.taste_prompts),
                                description = stringResource(R.string.taste_prompts_hint),
                                checked = prompts, onCheckedChange = ratingStore::setPromptsEnabled,
                            )
                        }
                    }
                    NotificationsSettings(notificationFeatures, catalogNames = catalogs.associate { it.id to it.name })
                }
                SettingsPage.ACCOUNT -> AccountPage(viewModel, catalogsViewModel, legacyMigration, onQuireSignIn)
                SettingsPage.SYNC -> SyncPage(viewModel, ratingStore, activitySync, onQuireSignIn)
                SettingsPage.CATALOGS -> CatalogsSettings(catalogsViewModel)
                SettingsPage.DOWNLOADS -> {
                    QueueNetworkSettings(queueStore)
                    StorageBudgetSettings(viewModel)
                }
                SettingsPage.AI -> AiPage(viewModel)
                SettingsPage.ABOUT -> AboutPage(onNavigateToLicenses)
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun QueueNetworkSettings(store: QueueStore) {
    val queue by store.state.collectAsState()
    QuireCard(Modifier.fillMaxWidth()) {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_wifi),
            description = stringResource(R.string.settings_wifi_hint),
            checked = queue.wifiOnly,
            onCheckedChange = store::setWifiOnly,
        )
    }
}

@Composable
private fun AppearancePage(viewModel: SettingsViewModel) {
    val appTheme by viewModel.appTheme.collectAsState()
    val backgroundStyle by viewModel.backgroundStyle.collectAsState()
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        AppearanceSettings(
            theme = appTheme,
            onFamilyChange = viewModel::setAppThemeFamily,
            onModeChange = viewModel::setAppThemeMode,
        )
    }

    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.background_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.background_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BackgroundChoices(backgroundStyle, onChange = viewModel::setBackgroundStyle)
        }
    }
}

@Composable
private fun AccountPage(
    viewModel: SettingsViewModel,
    catalogsViewModel: CatalogsViewModel,
    legacyMigration: ConnectServerViewModel.LegacyMigration,
    onQuireSignIn: () -> Unit,
) {
    val account by viewModel.account.collectAsState()
    val needsReauth by viewModel.needsReauth.collectAsState()
    val calibre by viewModel.calibre.collectAsState()
    val catalogs by catalogsViewModel.catalogs.collectAsState()
    QuireAccountSettings(
        account = account,
        needsReauth = needsReauth,
        legacyMigration = legacyMigration,
        hasCatalogs = catalogs.isNotEmpty(),
        onSignIn = onQuireSignIn,
        onSignOut = viewModel::signOut,
        pairing = viewModel.pairing.collectAsState().value,
        onAddDevice = viewModel::showPairingCode,
        onDismissPairing = viewModel::hidePairingCode,
    )

    if (account != null && account !is AccountCredentials.OpdsOnly) {
        GuestImportSettings(viewModel)
    }

    if (account is AccountCredentials.Basic) {
        // The legacy sign-in keeps its own form: this catalog is also the sync account.
        SectionLabel(stringResource(R.string.quire_account_legacy_sign_in))
        QuireCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = calibre.baseUrl,
                    onValueChange = viewModel::onBaseUrlChange,
                    label = { Text(stringResource(R.string.common_calibre_web_url)) },
                    isError = calibre.error != null,
                    supportingText = calibre.error?.let { message -> { Text(message.asString()) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = calibre.username,
                    onValueChange = viewModel::onUsernameChange,
                    label = { Text(stringResource(R.string.common_username)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = calibre.password,
                    onValueChange = viewModel::onPasswordChange,
                    label = { Text(stringResource(R.string.common_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = calibre.quireServerUrl,
                    onValueChange = viewModel::onQuireServerUrlChange,
                    label = { Text(stringResource(R.string.settings_quire_server_url_optional)) },
                    placeholder = { Text(stringResource(R.string.common_same_as_calibre_web_url)) },
                    supportingText = {
                        Text(stringResource(R.string.settings_only_set_this_if_sync_ai_run))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = viewModel::saveCalibre,
                    enabled = calibre.baseUrl.isNotBlank() && calibre.username.isNotBlank() && calibre.password.isNotBlank(),
                ) {
                    Text(if (calibre.saved) stringResource(R.string.common_saved) else stringResource(R.string.common_save))
                }
            }
        }
    }
}

@Composable
private fun ReaderPage(viewModel: SettingsViewModel) {
    val reader by viewModel.readerPreferences.collectAsState()
    SectionLabel(stringResource(R.string.common_reader_defaults))
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                Text(stringResource(R.string.common_font_size, "%.1fx".format(reader.fontScale)), style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = reader.fontScale.toFloat(),
                    onValueChange = { viewModel.setFontScale(it.toDouble()) },
                    valueRange = 0.5f..2.0f,
                    steps = 14,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Column {
                Text(stringResource(R.string.common_line_spacing, "%.1f".format(reader.lineSpacing)), style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = reader.lineSpacing.toFloat(),
                    onValueChange = { viewModel.setLineSpacing(it.toDouble()) },
                    valueRange = 1.0f..1.8f,
                    steps = 7,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Column {
                Text(stringResource(R.string.reader_page_theme), style = MaterialTheme.typography.bodyMedium)
                // A column, not a row: four themes with labels as long as stringResource(R.string.reader_dark_sepia)
                // overflow one line on a narrow screen, and this matches the font-family
                // picker just below.
                Column(Modifier.selectableGroup()) {
                    ReaderTheme.values().forEach { t ->
                        RadioOptionRow(
                            label = t.displayLabel().asString(),
                            selected = reader.theme == t,
                            onSelect = { viewModel.setTheme(t) },
                        )
                    }
                }
            }
            Column {
                Text(stringResource(R.string.common_font_family), style = MaterialTheme.typography.bodyMedium)
                Column(Modifier.selectableGroup()) {
                    ReaderFontFamily.values().forEach { f ->
                        RadioOptionRow(
                            label = f.displayLabel(),
                            selected = reader.fontFamily == f,
                            onSelect = { viewModel.setFontFamily(f) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncPage(
    viewModel: SettingsViewModel,
    ratingStore: RatingStore,
    activitySync: ReadingActivitySync,
    onQuireSignIn: () -> Unit,
) {
    val isConnected by viewModel.isConnected.collectAsState()
    val restoreRunning by viewModel.restoreRunning.collectAsState()
    val restoreProgress by viewModel.restoreProgress.collectAsState()
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        val syncState by viewModel.sync.collectAsState()
        val context = LocalContext.current

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!syncState.hasCredentials) {
                Text(
                    stringResource(R.string.settings_setup),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onQuireSignIn) { Text(stringResource(R.string.quire_account_sign_in)) }
            } else {
                val ts = syncState.lastSyncedAtMs
                Text(
                    if (ts == null) stringResource(R.string.common_not_synced_yet) else stringResource(R.string.progress_refreshed, formatRelative(ts)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                syncState.syncErrorCode?.let { code ->
                    val message = when (code) {
                        409L -> R.string.sync_edition_held
                        413L -> R.string.sync_position_large
                        else -> R.string.sync_retry_pending
                    }
                    Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Button(
                onClick = { viewModel.syncNow(context) },
                enabled = syncState.hasCredentials,
            ) { Text(stringResource(R.string.common_sync_now)) }
        }
    }

    QuireCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ActivitySyncSettings(activitySync)
            val enabled by ratingStore.syncEnabled.collectAsState()
            val status by ratingStore.syncStatus.collectAsState()
            RatingSyncControls(enabled, status, ratingStore::setSyncEnabled, ratingStore::refresh)
        }
    }
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        val context = LocalContext.current
        var pendingResetSync by remember { mutableStateOf(false) }

        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                Text(stringResource(R.string.common_reset_sync), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.settings_re_pull_everything_on_the_next_sync),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { pendingResetSync = true }) { Text(stringResource(R.string.common_reset_sync)) }
            }
            if (isConnected) {
                Column {
                    Text(stringResource(R.string.library_restore_in_progress_books), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.settings_re_download_the_books_you_d_started),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val restoreLabel = when {
                        restoreRunning && restoreProgress != null ->
                            stringResource(R.string.common_restoring, restoreProgress!!.done, restoreProgress!!.total)
                        restoreRunning -> stringResource(R.string.common_restoring_2)
                        else -> stringResource(R.string.library_restore_in_progress_books)
                    }
                    TextButton(
                        onClick = { viewModel.restoreInProgressBooks() },
                        enabled = !restoreRunning,
                    ) { Text(restoreLabel) }
                }
            }
        }

        if (pendingResetSync) {
            AlertDialog(
                onDismissRequest = { pendingResetSync = false },
                title = { Text(stringResource(R.string.common_reset_sync_2)) },
                text = { Text(stringResource(R.string.settings_next_sync_will_re_pull_everything_from)) },
                confirmButton = {
                    TextButton(onClick = {
                        viewModel.resetSync(context)
                        pendingResetSync = false
                    }) { Text(stringResource(R.string.common_reset)) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingResetSync = false }) { Text(stringResource(R.string.common_cancel)) }
                },
            )
        }

    }
}

@Composable
private fun AiPage(viewModel: SettingsViewModel) {
    val isConnected by viewModel.isConnected.collectAsState()
    val needsReauth by viewModel.needsReauth.collectAsState()
    val aiState by viewModel.ai.collectAsState()
    val deleteInFlight by viewModel.deleteProfileInFlight.collectAsState()
    val hasStoredDetails by viewModel.hasStoredDetails.collectAsState()
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        if (!isConnected || needsReauth || aiState.config?.configured != true) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.common_ai_not_configured), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.settings_your_administrator_has_not_configured_an_ai),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (hasStoredDetails) {
                    Spacer(Modifier.height(12.dp))
                    TidyDetailsSwitch(viewModel)
                }
            }
        } else {
            val cfg = aiState.config!!
            val enabled = aiState.preferences?.aiEnabled == true
            val health = aiState.health
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (health != null) {
                    AiHealthStatusBlock(health)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                        Text(
                            stringResource(R.string.settings_enable_ai_features_for_this_account),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.settings_when_enabled_quire_sends_the_title_author, cfg.baseUrlHost ?: stringResource(R.string.settings_ai_endpoint), cfg.modelId ?: stringResource(R.string.common_unknown)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (cfg.sourcesEnabled.isNotEmpty()) {
                            Text(
                                stringResource(R.string.settings_external_sources_used, cfg.sourcesEnabled.joinToString(", ")),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            stringResource(R.string.settings_nothing_is_sent_until_you_opt_in),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { viewModel.toggleAi(it) },
                    )
                }

                if (cfg.providers.size > 1) {
                    var providerMenuOpen by remember { mutableStateOf(false) }
                    Column {
                        Text(stringResource(R.string.settings_ai_provider), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.settings_ai_provider_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { providerMenuOpen = true },
                            enabled = !aiState.selectingProvider,
                        ) {
                            Text(cfg.providers.firstOrNull { it.id == cfg.providerId }?.label
                                ?: stringResource(R.string.settings_ai_provider_unavailable))
                        }
                        DropdownMenu(expanded = providerMenuOpen, onDismissRequest = { providerMenuOpen = false }) {
                            cfg.providers.forEach { provider ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(provider.label)
                                            Text(provider.baseUrlHost, style = MaterialTheme.typography.bodySmall)
                                        }
                                    },
                                    onClick = {
                                        providerMenuOpen = false
                                        viewModel.setAiProvider(provider.id)
                                    },
                                )
                            }
                        }
                        if (aiState.providerChangeFailed) {
                            Text(stringResource(R.string.settings_ai_provider_change_failed), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                // Also with AI off while found details are stored, so they can be put away.
                if ((enabled && cfg.detailsSupported) || hasStoredDetails) {
                    TidyDetailsSwitch(viewModel)
                }

                if (enabled) {
                    val tone = aiState.preferences?.style?.tone ?: "neutral"
                    var menuOpen by remember { mutableStateOf(false) }
                    Column {
                        Text(stringResource(R.string.common_insight_tone), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.settings_how_book_insights_are_written),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { menuOpen = true }) {
                            Text(toneLabel(tone))
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            listOf("neutral", "enthusiastic", "scholarly", "casual").forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(toneLabel(option)) },
                                    onClick = {
                                        viewModel.setStyleTone(option)
                                        menuOpen = false
                                    },
                                )
                            }
                        }
                    }

                    // PR-η: user-initiated bulk sync of /ai/v1/insights/sync.
                    Column {
                        Text(stringResource(R.string.common_refresh_insights), style = MaterialTheme.typography.titleMedium)
                        Text(
                            buildString {
                                val last = aiState.lastInsightSyncMs
                                append(
                                    if (last != null) stringResource(R.string.settings_last_synced_sentence, formatRelative(last))
                                    else stringResource(R.string.common_not_yet_synced),
                                )
                                when (val s = aiState.syncStatus) {
                                    is InsightSyncStatus.Syncing -> append(stringResource(R.string.common_syncing))
                                    is InsightSyncStatus.Error -> {
                                        append(" ")
                                        append(stringResource(R.string.settings_last_attempt_failed_sentence, s.message.asString()))
                                    }
                                    InsightSyncStatus.Idle -> Unit
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { viewModel.refreshInsights() },
                            enabled = aiState.syncStatus !is InsightSyncStatus.Syncing,
                        ) { Text(stringResource(R.string.common_refresh_insights)) }
                    }

                    val language = aiState.preferences?.style?.language ?: "auto"
                    var langMenuOpen by remember { mutableStateOf(false) }
                    Column {
                        Text(stringResource(R.string.common_insight_language), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.settings_language_the_model_writes_insights_in_auto),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { langMenuOpen = true }) {
                            Text(
                                LANGUAGE_OPTIONS.firstOrNull { it.first == language }?.second
                                    ?.let { if (language == "auto") stringResource(R.string.common_auto) else it }
                                    ?: language,
                            )
                        }
                        DropdownMenu(
                            expanded = langMenuOpen,
                            onDismissRequest = { langMenuOpen = false },
                        ) {
                            LANGUAGE_OPTIONS.forEach { (code, label) ->
                                DropdownMenuItem(
                                    text = { Text(if (code == "auto") stringResource(R.string.common_auto) else label) },
                                    onClick = {
                                        viewModel.setStyleLanguage(code)
                                        langMenuOpen = false
                                    },
                                )
                            }
                        }
                    }

                    // PR-δ: delete server-side reader profile.
                    Column {
                        Text(
                            stringResource(R.string.common_reader_profile),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.settings_removes_the_ai_generated_profile_from_the),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { viewModel.deleteReaderProfile() },
                            enabled = !deleteInFlight,
                        ) {
                            Text(
                                if (deleteInFlight) stringResource(R.string.common_deleting) else stringResource(R.string.common_delete_reader_profile),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutPage(onNavigateToLicenses: () -> Unit) {
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                Text(stringResource(R.string.brand_name), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.common_a_reader_for_your_shelf),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(R.string.common_open_source_licenses),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onNavigateToLicenses)
                    .padding(vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun QuireAccountSettings(
    account: AccountCredentials?,
    needsReauth: Boolean,
    legacyMigration: ConnectServerViewModel.LegacyMigration,
    hasCatalogs: Boolean,
    onSignIn: () -> Unit,
    onSignOut: (keepCatalogs: Boolean) -> Unit,
    pairing: PairingState,
    onAddDevice: () -> Unit,
    onDismissPairing: () -> Unit,
) {
    val native = account as? AccountCredentials.Bearer
    val legacy = account is AccountCredentials.Basic
    var confirmDisconnect by remember { mutableStateOf(false) }
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(
                    when {
                        native != null && needsReauth -> R.string.quire_account_expired
                        native != null -> R.string.quire_account_connected
                        // Calibre-Web sign-in is being phased out: say what to do about it.
                        legacy && legacyMigration == ConnectServerViewModel.LegacyMigration.OFFERED ->
                            R.string.quire_account_legacy_retiring_create
                        legacy && legacyMigration == ConnectServerViewModel.LegacyMigration.UNAVAILABLE ->
                            R.string.quire_account_legacy_retiring_admin
                        legacy -> R.string.quire_account_legacy
                        else -> R.string.quire_account_sign_in_description
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (native != null) {
                Text(native.baseUrl, style = MaterialTheme.typography.bodySmall)
                if ('@' in native.email) Text(native.email, style = MaterialTheme.typography.bodySmall)
            }
            if (native == null || needsReauth) {
                Button(onClick = onSignIn) {
                    Text(
                        stringResource(
                            when {
                                needsReauth -> R.string.quire_account_sign_in_again
                                // The sign-in screen offers creating the account, from the same check.
                                legacy && legacyMigration == ConnectServerViewModel.LegacyMigration.OFFERED ->
                                    R.string.quire_migration_title
                                else -> R.string.quire_account_sign_in
                            },
                        ),
                    )
                }
            }
            if (native != null && !needsReauth) {
                Button(onClick = onAddDevice) { Text(stringResource(R.string.quire_pairing_add_device)) }
            }
            if (native != null || legacy) {
                TextButton(onClick = { confirmDisconnect = true }) {
                    Text(stringResource(R.string.quire_account_sign_out))
                }
            }
        }
    }
    if (pairing != PairingState.Hidden) {
        AlertDialog(
            onDismissRequest = onDismissPairing,
            title = { Text(stringResource(R.string.quire_pairing_add_device)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (pairing) {
                        is PairingState.Ready -> {
                            PairingQr(pairing.code, Modifier.fillMaxWidth().aspectRatio(1f))
                            Text(stringResource(R.string.quire_pairing_show_help))
                        }
                        PairingState.Failed -> Text(stringResource(R.string.quire_pairing_failed))
                        else -> CircularProgressIndicator()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissPairing) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
    if (confirmDisconnect && (native != null || legacy)) {
        // A real sign-out asks what happens to the saved logins; an expired session never comes here.
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            title = { Text(stringResource(R.string.quire_account_sign_out)) },
            text = {
                Text(stringResource(if (hasCatalogs) R.string.quire_account_sign_out_catalogs else R.string.quire_account_sign_out_confirm))
            },
            confirmButton = {
                if (hasCatalogs) {
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = {
                            confirmDisconnect = false
                            onSignOut(true)
                        }) { Text(stringResource(R.string.catalogs_keep)) }
                        TextButton(
                            onClick = {
                                confirmDisconnect = false
                                onSignOut(false)
                            },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) { Text(stringResource(R.string.catalogs_remove_all)) }
                    }
                } else {
                    TextButton(onClick = {
                        confirmDisconnect = false
                        onSignOut(true)
                    }) { Text(stringResource(R.string.quire_account_sign_out)) }
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisconnect = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun formatRelative(epochMs: Long): String {
    val deltaSec = (System.currentTimeMillis() - epochMs) / 1000
    return when {
        deltaSec < 60 -> stringResource(R.string.common_just_now)
        deltaSec < 3600 -> stringResource(R.string.common_m_ago, deltaSec / 60)
        deltaSec < 86_400 -> stringResource(R.string.common_h_ago, deltaSec / 3600)
        else -> stringResource(R.string.common_d_ago, deltaSec / 86_400)
    }
}

/** Parse an ISO-8601 timestamp into epoch millis, returning null on failure. */
private fun parseIsoOrNull(iso: String?): Long? {
    if (iso == null) return null
    return try {
        Instant.parse(iso).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

@Composable
private fun AiHealthStatusBlock(health: AiHealthResponse) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.common_status_2), style = MaterialTheme.typography.titleMedium)

        // Provider row.
        val providerCheckedMs = parseIsoOrNull(health.providerLastCheckedAt)
        val providerFailureMs = parseIsoOrNull(health.lastFailureAt)
        val (providerText, providerColor) = when (health.providerReachable) {
            null -> stringResource(R.string.settings_provider_not_yet_checked) to MaterialTheme.colorScheme.onSurfaceVariant
            true -> {
                val modelSuffix = health.modelId?.let { stringResource(R.string.common_model_2, it) } ?: ""
                val whenSuffix = providerCheckedMs?.let { stringResource(R.string.common_checked, formatRelative(it)) } ?: ""
                stringResource(R.string.settings_provider_reachable, modelSuffix, whenSuffix) to MaterialTheme.colorScheme.onSurface
            }
            false -> {
                val errClass = health.lastFailureClass ?: stringResource(R.string.common_unknown_error)
                val whenSuffix = providerFailureMs?.let { stringResource(R.string.common_time_suffix, formatRelative(it)) } ?: ""
                stringResource(R.string.settings_provider_unreachable, errClass, whenSuffix) to MaterialTheme.colorScheme.error
            }
        }
        Text(
            providerText,
            style = MaterialTheme.typography.bodyMedium,
            color = providerColor,
        )

        // Retrieval sources, one row each.
        health.retrievalSources.forEach { source ->
            val (text, color) = formatRetrievalSource(source)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
        }
    }
}

@Composable
private fun formatRetrievalSource(source: RetrievalSourceHealth): Pair<String, androidx.compose.ui.graphics.Color> {
    val label = source.name.replaceFirstChar { it.uppercase() }
    val checkedMs = parseIsoOrNull(source.lastCheckedAt)
    return when (source.reachable) {
        null -> stringResource(R.string.common_not_yet_checked, label) to MaterialTheme.colorScheme.onSurfaceVariant
        true -> {
            val whenSuffix = checkedMs?.let { stringResource(R.string.common_checked, formatRelative(it)) } ?: ""
            stringResource(R.string.common_reachable, label, whenSuffix) to MaterialTheme.colorScheme.onSurface
        }
        false -> {
            val whenSuffix = checkedMs?.let { stringResource(R.string.common_time_suffix, formatRelative(it)) } ?: ""
            stringResource(R.string.common_unreachable, label, whenSuffix) to MaterialTheme.colorScheme.error
        }
    }
}

@Composable
internal fun AppearanceSettings(
    theme: AppTheme,
    onFamilyChange: (ThemeFamily) -> Unit,
    onModeChange: (ThemeMode) -> Unit,
) {
    val dark = theme.isDark(isSystemInDarkTheme())
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.appearance_theme), style = MaterialTheme.typography.titleSmall)
            ThemePicker(theme.family, dark, onFamilyChange)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.appearance_mode), style = MaterialTheme.typography.titleSmall)
            AppearanceModePicker(theme.mode, onModeChange)
        }
    }
}

@Composable
private fun ThemePicker(selected: ThemeFamily, dark: Boolean, onSelect: (ThemeFamily) -> Unit) {
    val families = ThemeFamily.entries
    val labels = families.map { family ->
        val light = stringResource(family.light.label)
        if (family.light.label == family.dark.label) light
        else stringResource(R.string.appearance_theme_pair, light, stringResource(family.dark.label))
    }
    val gap = 8.dp
    val labelStyle = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
    val minWidth = widestLabel(labels.flatMap { it.split(' ') }, labelStyle) + gap
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = ((maxWidth + gap) / (minWidth + gap)).toInt().coerceIn(1, families.size)
        Column(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            families.indices.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { index ->
                        val family = families[index]
                        ThemeSwatch(
                            palette = family.palette(dark),
                            label = labels[index],
                            selected = selected == family,
                            modifier = Modifier.weight(1f),
                            onSelect = { onSelect(family) },
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceModePicker(selected: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    val modes = ThemeMode.entries
    val labels = modes.map { stringResource(it.label) }
    // Reserve room for the check glyph and horizontal padding in each segment.
    val segmentWidth = widestLabel(labels, MaterialTheme.typography.labelLarge) + 52.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < segmentWidth * modes.size) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                modes.forEachIndexed { index, mode ->
                    RadioOptionRow(labels[index], selected == mode, onSelect = { onSelect(mode) })
                }
            }
        } else {
            val colors = MaterialTheme.colorScheme
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                modes.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = selected == mode,
                        onClick = { onSelect(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = colors.primaryContainer,
                            activeContentColor = colors.onPrimaryContainer,
                        ),
                    ) { Text(labels[index]) }
                }
            }
        }
    }
}

@Composable
private fun widestLabel(labels: List<String>, style: TextStyle): Dp {
    val measurer = rememberTextMeasurer()
    val width = labels.maxOf { measurer.measure(it, style = style, softWrap = false, maxLines = 1).size.width }
    return with(LocalDensity.current) { width.toDp() }
}

/** Show the active variant's accent, surfaces, and supporting color at a glance. */
@Composable
private fun ThemeSwatch(
    palette: Palette,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit,
) {
    val preview = palette.colors
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(78.dp)
                .clearAndSetSemantics {}
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) colors.onSurface else colors.outlineVariant,
                    shape = shape,
                )
                .padding(3.dp)
                .clip(MaterialTheme.shapes.small),
        ) {
            Row(Modifier.fillMaxWidth().weight(1f)) {
                Box(Modifier.weight(3f).fillMaxHeight().background(preview.primary)) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.align(Alignment.TopStart).padding(5.dp).size(18.dp),
                            tint = preview.onPrimary,
                        )
                    }
                }
                Column(Modifier.weight(2f).fillMaxHeight()) {
                    Spacer(Modifier.weight(1f).fillMaxWidth().background(preview.surface))
                    Spacer(Modifier.weight(1f).fillMaxWidth().background(preview.surfaceContainer))
                }
            }
            Spacer(Modifier.fillMaxWidth().height(14.dp).background(preview.secondary))
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            fontWeight = if (selected) FontWeight.SemiBold else null,
            color = colors.onSurface,
        )
    }
}

/** "Record reading statistics", and clearing what is stored. Turning it off offers to clear. */
@Composable
private fun BackgroundChoices(selected: BackgroundStyle, onChange: (BackgroundStyle) -> Unit) {
    val labels = BackgroundStyle.entries.map { stringResource(it.label) }
    val textStyle = MaterialTheme.typography.bodyMedium
    val wordWidth = widestLabel(labels.flatMap { it.split(' ') }, textStyle)
    val radioWidth = 24.dp
    val tileGap = 12.dp
    val labelGap = 4.dp
    val rowGap = 8.dp

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tileWidth = (maxWidth - tileGap * (labels.size - 1)) / labels.size
        if (tileWidth >= wordWidth + radioWidth + labelGap + 1.dp) {
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(tileGap)) {
                BackgroundStyle.entries.forEachIndexed { index, style ->
                    val checked = selected == style
                    Column(
                        Modifier.weight(1f).selectable(
                            selected = checked, role = Role.RadioButton, onClick = { onChange(style) },
                        ),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BackgroundPreview(style, checked, Modifier.fillMaxWidth().height(76.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(labelGap)) {
                            RadioButton(selected = checked, onClick = null, modifier = Modifier.size(radioWidth))
                            Text(labels[index], modifier = Modifier.padding(top = 2.dp), style = textStyle)
                        }
                    }
                }
            }
        } else {
            val previewWidth = (maxWidth - wordWidth - radioWidth - rowGap * 2 - 1.dp).coerceIn(24.dp, 72.dp)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(rowGap)) {
                BackgroundStyle.entries.forEachIndexed { index, style ->
                    val checked = selected == style
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                            selected = checked, role = Role.RadioButton, onClick = { onChange(style) },
                        ),
                        horizontalArrangement = Arrangement.spacedBy(rowGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = checked, onClick = null, modifier = Modifier.size(radioWidth))
                        Text(labels[index], Modifier.weight(1f), style = textStyle)
                        BackgroundPreview(style, checked, Modifier.size(width = previewWidth, height = 48.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun BackgroundPreview(style: BackgroundStyle, selected: Boolean, modifier: Modifier) {
    val shape = MaterialTheme.shapes.medium
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.clip(shape).background(colors.surface)
            .border(1.dp, if (selected) colors.primary else colors.outline, shape),
    ) {
        ArtworkBackground(Modifier.matchParentSize(), style)
    }
}

@Composable
private fun ReadingStatsSettings(viewModel: SettingsViewModel) {
    val flow = viewModel.recordReadingStats ?: return
    val recording by flow.collectAsState()
    val targets = viewModel.localStatsTarget ?: return
    val currentTarget by targets.collectAsState(initial = null)
    val target = currentTarget
    val failed by viewModel.clearStatsFailed.collectAsState()
    var offerClear by remember(target) { mutableStateOf(false) }
    var confirmClear by remember(target) { mutableStateOf(false) }
    if (failed) ClearStatisticsError(viewModel::dismissStatsError)
    SectionLabel(stringResource(R.string.stats_title))
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_record_stats),
                description = stringResource(
                    R.string.settings_record_stats_description,
                    stringResource(R.string.profile_tab),
                    stringResource(R.string.profile_statistics),
                ),
                checked = recording,
                onCheckedChange = { on ->
                    viewModel.setRecordReadingStats(on)
                    if (!on && target != null) offerClear = true
                },
            )
            TextButton(
                onClick = { confirmClear = true },
                enabled = target != null,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.stats_clear)) }
        }
    }
    if (offerClear && target != null) {
        AlertDialog(
            onDismissRequest = { offerClear = false },
            title = { Text(stringResource(R.string.settings_stats_off_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.settings_stats_off_body))
                    Text(stringResource(R.string.stats_clear_body))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearReadingStats(target)
                        offerClear = false
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.stats_clear_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { offerClear = false }) { Text(stringResource(R.string.settings_stats_keep)) }
            },
        )
    }
    if (confirmClear && target != null) {
        ClearStatisticsDialog(
            onConfirm = {
                viewModel.clearReadingStats(target)
                confirmClear = false
            },
            onDismiss = { confirmClear = false },
        )
    }
}

/** "Tidy up book details", on or off. */
@Composable
private fun TidyDetailsSwitch(viewModel: SettingsViewModel) {
    val tidyDetails by viewModel.tidyDetails.collectAsState()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
            Text(stringResource(R.string.settings_tidy_book_details), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.settings_tidy_book_details_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = tidyDetails, onCheckedChange = viewModel::setTidyDetails)
    }
}


@Composable
private fun GuestImportSettings(viewModel: SettingsViewModel) {
    val state by viewModel.guestImport.collectAsState()
    QuireCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.guest_import_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.guest_import_hint), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = viewModel::previewGuestImport, enabled = !state.busy) {
                Text(stringResource(R.string.guest_import_preview))
            }
            if (state.failed && state.preview == null) Text(stringResource(R.string.guest_import_failed), color = MaterialTheme.colorScheme.error)
        }
    }
    val preview = state.preview ?: return
    var progress by remember(preview) { mutableStateOf(false) }
    var highlights by remember(preview) { mutableStateOf(false) }
    var history by remember(preview) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = viewModel::dismissGuestImport,
        title = { Text(stringResource(R.string.guest_import_preview)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.guest_import_destination, preview.destination))
                if (preview.progressDocumentIds.isNotEmpty()) SettingsSwitchRow(
                    title = stringResource(R.string.guest_import_progress, preview.progressDocumentIds.size), checked = progress,
                    onCheckedChange = { progress = it }, description = stringResource(R.string.guest_import_progress_hint))
                if (preview.highlightIds.isNotEmpty()) SettingsSwitchRow(
                    title = stringResource(R.string.guest_import_highlights, preview.highlightIds.size), checked = highlights,
                    onCheckedChange = { highlights = it }, description = stringResource(R.string.guest_import_highlights_hint))
                if (preview.sessionIds.isNotEmpty()) SettingsSwitchRow(
                    title = stringResource(R.string.guest_import_history, preview.sessionIds.size), checked = history,
                    onCheckedChange = { history = it }, description = stringResource(R.string.guest_import_history_hint))
                if (preview.progressDocumentIds.isEmpty() && preview.highlightIds.isEmpty() && preview.sessionIds.isEmpty())
                    Text(stringResource(R.string.guest_import_empty))
                if (state.failed) Text(stringResource(R.string.guest_import_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.importGuest(GuestImportChoices(progress, highlights, history)) },
                enabled = !state.busy && (progress || highlights || history)) { Text(stringResource(R.string.guest_import_confirm)) }
        },
        dismissButton = { TextButton(onClick = viewModel::dismissGuestImport, enabled = !state.busy) { Text(stringResource(R.string.guest_import_keep_local)) } },
    )
}
