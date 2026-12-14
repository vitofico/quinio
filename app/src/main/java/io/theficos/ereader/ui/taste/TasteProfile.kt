package io.theficos.ereader.ui.taste

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.theficos.ereader.EReaderApp
import io.theficos.ereader.taste.*
import io.theficos.ereader.ui.components.QuireCard
import io.theficos.ereader.ui.components.SectionLabel
import io.theficos.ereader.ui.settings.SettingsSwitchRow
import io.theficos.quire.R
import kotlin.math.roundToInt

internal data class GenreScore(val genre: TasteGenre, val mean: Double, val size: Int)

internal fun topGenres(estimates: Map<String, TasteEstimate>, score: (String, TasteEstimate) -> Int?): List<GenreScore> =
    estimates.entries.filter { it.value.genre != TasteGenre.OTHER }
        .groupBy { it.value.genre }
        .mapNotNull { (genre, books) ->
            val values = books.mapNotNull { score(it.key, it.value) }
            if (values.isEmpty()) null else GenreScore(genre, values.average(), values.size)
        }
        .sortedWith(compareByDescending<GenreScore> { it.mean }.thenByDescending { it.size }.thenBy { it.genre })
        .take(3)

@Composable
internal fun TasteProfile() {
    val container = (LocalContext.current.applicationContext as? EReaderApp)?.container ?: return
    val store = container.ratings
    val votes by store.ratings.collectAsState()
    val estimates by container.taste.estimates.collectAsState()
    val enabled by store.syncEnabled.collectAsState()
    val status by store.syncStatus.collectAsState()
    val prompts by store.promptsEnabled.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(false) }
    QuireCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel(stringResource(R.string.taste_profile))
            Text(stringResource(R.string.taste_count, votes.size))
            val count = remember(estimates) { estimates.values.count { it.appreciation != null } }
            Text(stringResource(R.string.taste_summary, count))
            TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.common_show_less else R.string.taste_settings))
            }
            if (expanded) {
                Text(stringResource(R.string.taste_profile_hint), style = MaterialTheme.typography.bodyMedium)
                val means = remember(estimates) {
                    val books = estimates.values
                    listOf(
                        R.string.taste_engagement to books.mapNotNull { it.engagement },
                        R.string.taste_appreciation to books.mapNotNull { it.appreciation },
                        R.string.taste_confidence to books.filter { it.appreciation != null }.map { it.confidence },
                    ).filter { it.second.isNotEmpty() }.map { (label, scores) -> label to scores.average() }
                }
                if (means.isNotEmpty()) {
                    Text(stringResource(R.string.taste_means), style = MaterialTheme.typography.titleMedium)
                    means.forEach { (label, mean) ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(label), Modifier.weight(1f))
                            Text(if (label == R.string.taste_appreciation) stringResource(R.string.taste_mean, 1 + mean / 25.0)
                                else stringResource(R.string.taste_score, mean.roundToInt()))
                        }
                    }
                    Text(stringResource(R.string.taste_confidence_hint), style = MaterialTheme.typography.bodySmall)
                }
                val rated = remember(estimates, votes) { topGenres(estimates) { key, _ -> votes[key] } }
                val engaged = remember(estimates) { topGenres(estimates) { _, e -> e.engagement } }
                GenreList(R.string.taste_top_rated, rated, stars = true)
                GenreList(R.string.taste_top_engaged, engaged, stars = false)
                Text(stringResource(R.string.taste_learning), style = MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                SettingsSwitchRow(
                    title = stringResource(R.string.taste_prompts),
                    description = stringResource(R.string.taste_prompts_hint),
                    checked = prompts, onCheckedChange = store::setPromptsEnabled,
                )
                RatingSyncControls(enabled, status, store::setSyncEnabled, store::refresh)
            }
        }
    }
}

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

@Composable
private fun GenreList(label: Int, scores: List<GenreScore>, stars: Boolean) {
    if (scores.isEmpty()) return
    Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
    scores.forEach { score ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(score.genre.label()))
                Text(stringResource(R.string.taste_sample, score.size), style = MaterialTheme.typography.bodySmall)
            }
            Text(if (stars) stringResource(R.string.taste_mean, score.mean)
                else stringResource(R.string.taste_score, score.mean.roundToInt()))
        }
    }
}
