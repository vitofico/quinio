package io.theficos.ereader.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.theficos.ereader.data.ai.AiConfig
import io.theficos.ereader.ui.components.QuireCard
import io.theficos.ereader.ui.components.QuireLoading
import io.theficos.ereader.ui.components.StatusText
import io.theficos.ereader.ui.toneLabel
import io.theficos.quire.R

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

private val TONE_OPTIONS = listOf("neutral", "enthusiastic", "scholarly", "casual")

@Composable
internal fun AiPage(viewModel: SettingsViewModel, onQuireSignIn: () -> Unit) {
    val isConnected by viewModel.isConnected.collectAsState()
    val needsReauth by viewModel.needsReauth.collectAsState()
    val aiState by viewModel.ai.collectAsState()
    val deleteInFlight by viewModel.deleteProfileInFlight.collectAsState()
    val hasStoredDetails by viewModel.hasStoredDetails.collectAsState()
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val config = aiState.config?.takeIf { isConnected && !needsReauth && it.configured }
            if (config == null) {
                AiUnavailable(
                    signedIn = isConnected,
                    expired = needsReauth,
                    state = aiState,
                    onSignIn = onQuireSignIn,
                    onRetry = viewModel::refreshAi,
                )
                if (hasStoredDetails) TidyDetailsSwitch(viewModel)
            } else {
                aiState.health?.let { AiHealthStatusBlock(it) }
                AiSwitch(config, aiState, viewModel::toggleAi)
                AiProviderSetting(config, aiState, viewModel::setAiProvider)
                val enabled = aiState.preferences?.aiEnabled == true
                // Also with AI off while found details are stored, so they can be put away.
                if ((enabled && config.detailsSupported) || hasStoredDetails) TidyDetailsSwitch(viewModel)
                if (enabled) {
                    AiToneSetting(aiState, viewModel::setStyleTone)
                    RefreshInsights(aiState, viewModel::refreshInsights)
                    AiLanguageSetting(aiState, viewModel::setStyleLanguage)
                    DeleteReaderProfile(deleteInFlight, viewModel::deleteReaderProfile)
                }
            }
        }
    }
}

/** Why there are no AI settings to show, and what the reader can do about it. */
@Composable
internal fun AiUnavailable(signedIn: Boolean, expired: Boolean, state: AiState, onSignIn: () -> Unit, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            !signedIn || expired -> {
                Text(
                    stringResource(if (expired) R.string.quire_account_expired else R.string.settings_ai_signed_out),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = onSignIn) {
                    Text(stringResource(if (expired) R.string.quire_account_sign_in_again else R.string.quire_account_sign_in))
                }
            }
            state.config != null -> {
                Text(stringResource(R.string.common_ai_not_configured), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.settings_your_administrator_has_not_configured_an_ai),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.configFailed -> {
                StatusText(stringResource(R.string.library_couldn_t_reach_the_server))
                TextButton(onClick = onRetry) { Text(stringResource(R.string.common_retry)) }
            }
            else -> QuireLoading()
        }
    }
}

@Composable
internal fun AiSwitch(config: AiConfig, state: AiState, onChange: (Boolean) -> Unit) {
    Column {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_enable_ai_features_for_this_account),
            description = stringResource(
                R.string.settings_when_enabled_quire_sends_the_title_author,
                config.baseUrlHost ?: stringResource(R.string.settings_ai_endpoint),
                config.modelId ?: stringResource(R.string.common_unknown),
            ),
            checked = state.preferences?.aiEnabled == true,
            onCheckedChange = onChange,
            enabled = !state.toggling,
        )
        if (config.sourcesEnabled.isNotEmpty()) {
            SettingDescription(stringResource(R.string.settings_external_sources_used, config.sourcesEnabled.joinToString(", ")))
        }
        SettingDescription(stringResource(R.string.settings_nothing_is_sent_until_you_opt_in))
    }
}

@Composable
private fun AiProviderSetting(config: AiConfig, state: AiState, onSelect: (String) -> Unit) {
    if (config.providers.size <= 1) return
    Column {
        MenuSetting(
            title = stringResource(R.string.settings_ai_provider),
            description = stringResource(R.string.settings_ai_provider_description),
            value = config.providers.firstOrNull { it.id == config.providerId }?.label
                ?: stringResource(R.string.settings_ai_provider_unavailable),
            selectedId = config.providerId,
            choices = config.providers.map { MenuChoice(it.id, it.label, it.baseUrlHost) },
            enabled = !state.selectingProvider,
            onSelect = onSelect,
        )
        if (state.providerChangeFailed) StatusText(stringResource(R.string.settings_ai_provider_change_failed))
    }
}

@Composable
private fun AiToneSetting(state: AiState, onSelect: (String) -> Unit) {
    val tone = state.preferences?.style?.tone ?: "neutral"
    MenuSetting(
        title = stringResource(R.string.common_insight_tone),
        description = stringResource(R.string.settings_how_book_insights_are_written),
        value = toneLabel(tone),
        selectedId = tone,
        choices = TONE_OPTIONS.map { MenuChoice(it, toneLabel(it)) },
        enabled = !state.toggling,
        onSelect = onSelect,
    )
}

@Composable
private fun AiLanguageSetting(state: AiState, onSelect: (String) -> Unit) {
    val language = state.preferences?.style?.language ?: "auto"
    val choices = LANGUAGE_OPTIONS.map { (code, label) ->
        MenuChoice(code, if (code == "auto") stringResource(R.string.common_auto) else label)
    }
    MenuSetting(
        title = stringResource(R.string.common_insight_language),
        description = stringResource(R.string.settings_language_the_model_writes_insights_in_auto),
        value = choices.firstOrNull { it.id == language }?.label ?: language,
        selectedId = language,
        choices = choices,
        enabled = !state.toggling,
        onSelect = onSelect,
    )
}

/** PR-η: user-initiated bulk sync of /ai/v1/insights/sync. */
@Composable
private fun RefreshInsights(state: AiState, onRefresh: () -> Unit) {
    Column {
        Text(stringResource(R.string.common_refresh_insights), style = MaterialTheme.typography.titleMedium)
        SettingDescription(
            buildString {
                val last = state.lastInsightSyncMs
                append(
                    if (last != null) stringResource(R.string.settings_last_synced_sentence, formatRelative(last))
                    else stringResource(R.string.common_not_yet_synced),
                )
                when (val s = state.syncStatus) {
                    is InsightSyncStatus.Syncing -> append(stringResource(R.string.common_syncing))
                    is InsightSyncStatus.Error -> {
                        append(" ")
                        append(stringResource(R.string.settings_last_attempt_failed_sentence, s.message.asString()))
                    }
                    InsightSyncStatus.Idle -> Unit
                }
            },
        )
        Button(onClick = onRefresh, enabled = state.syncStatus !is InsightSyncStatus.Syncing) {
            Text(stringResource(R.string.common_refresh_insights))
        }
    }
}

/** PR-δ: delete the server-side reader profile, after asking. */
@Composable
internal fun DeleteReaderProfile(deleting: Boolean, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Column {
        Text(stringResource(R.string.common_reader_profile), style = MaterialTheme.typography.titleMedium)
        SettingDescription(stringResource(R.string.settings_removes_the_ai_generated_profile_from_the))
        Button(onClick = { confirm = true }, enabled = !deleting) {
            Text(stringResource(if (deleting) R.string.common_deleting else R.string.common_delete_reader_profile))
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.common_delete_reader_profile)) },
            text = { Text(stringResource(R.string.settings_delete_profile_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = false
                        onDelete()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.common_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
}

/** "Tidy up book details", on or off. */
@Composable
private fun TidyDetailsSwitch(viewModel: SettingsViewModel) {
    val tidyDetails by viewModel.tidyDetails.collectAsState()
    SettingsSwitchRow(
        title = stringResource(R.string.settings_tidy_book_details),
        description = stringResource(R.string.settings_tidy_book_details_description),
        checked = tidyDetails,
        onCheckedChange = viewModel::setTidyDetails,
    )
}

internal data class MenuChoice(val id: String, val label: String, val detail: String? = null)

/** A setting whose [value] is picked from a menu. The button reads as "title, value" to TalkBack. */
@Composable
internal fun MenuSetting(
    title: String,
    description: String,
    value: String,
    selectedId: String?,
    choices: List<MenuChoice>,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium)
        SettingDescription(description)
        Box {
            TextButton(
                onClick = { open = true },
                enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "$title, $value" },
            ) {
                Text(value)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                choices.forEach { choice ->
                    val current = choice.id == selectedId
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(choice.label)
                                choice.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                        },
                        trailingIcon = if (current) ({ Icon(Icons.Filled.Check, contentDescription = null) }) else null,
                        onClick = {
                            open = false
                            onSelect(choice.id)
                        },
                        modifier = Modifier.semantics { selected = current },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingDescription(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
