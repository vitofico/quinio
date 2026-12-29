package io.theficos.ereader.ui.taste

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.theficos.ereader.EReaderApp
import io.theficos.ereader.core.model.Document
import io.theficos.ereader.taste.*
import io.theficos.ereader.ui.components.LabeledCheckbox
import io.theficos.ereader.ui.components.QuireCard
import io.theficos.ereader.ui.stats.statsKey
import io.theficos.quire.R
import java.util.Locale

@Composable
private fun Stars(selected: Int?, onSelect: (Int) -> Unit) {
    Row(Modifier.widthIn(max = 280.dp).fillMaxWidth().selectableGroup()) {
        for (stars in 1..5) {
            val filled = stars <= (selected ?: 0)
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .selectable(stars == selected, role = Role.RadioButton, onClick = { onSelect(stars) }),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (filled) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = stringResource(R.string.taste_star, stars),
                    tint = if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun FinishRating(document: Document, canShow: Boolean) {
    val store = (LocalContext.current.applicationContext as? EReaderApp)?.container?.ratings ?: return
    var dismissed by rememberSaveable(document.statsKey) { mutableStateOf(false) }
    if (dismissed) return
    val enabled by store.promptsEnabled.collectAsState()
    val ratings by store.ratings.collectAsState()
    if (!enabled || document.statsKey in ratings) {
        LaunchedEffect(Unit) { dismissed = true }
    } else if (canShow) {
        FinishRatingDialog(document.title, onRate = { stars ->
            store.rate(document.statsKey, stars)
            dismissed = true
        }, onDismiss = { dismissed = true }, onDisable = { store.setPromptsEnabled(false) })
    }
}

// This surface deliberately takes no estimate. The reader chooses independently.
@Composable
internal fun FinishRatingDialog(title: String, onRate: (Int) -> Unit, onDismiss: () -> Unit, onDisable: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    var askAgain by rememberSaveable { mutableStateOf(true) }
    fun close(save: Boolean) {
        if (!askAgain) onDisable()
        if (save) selected?.let(onRate) else onDismiss()
    }
    AlertDialog(
        onDismissRequest = { close(false) },
        title = { Text(stringResource(R.string.taste_question)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Stars(selected) { selected = it }
                LabeledCheckbox(stringResource(R.string.taste_prompts), askAgain) { askAgain = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { close(true) }, enabled = selected != null) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = { TextButton(onClick = { close(false) }) { Text(stringResource(R.string.taste_skip)) } },
    )
}

@Composable
internal fun BookTaste(bookKey: String, compact: Boolean = false) {
    val container = (LocalContext.current.applicationContext as? EReaderApp)?.container ?: return
    val votes by container.ratings.ratings.collectAsState()
    val estimates by container.taste.estimates.collectAsState()
    key(bookKey) {
        val vote = votes[bookKey]
        val loading = estimates == null
        val estimate = estimates?.get(bookKey)
        val rate: (Int?) -> Unit = { container.ratings.rate(bookKey, it) }
        if (compact) {
            var expanded by rememberSaveable { mutableStateOf(false) }
            TextButton(onClick = { expanded = !expanded }) {
                Text(when {
                    expanded -> stringResource(R.string.common_show_less)
                    vote != null -> stringResource(R.string.taste_your_rating) + " · " + stringResource(R.string.taste_star, vote)
                    estimate?.appreciation != null -> stringResource(R.string.taste_appreciation) + " · " +
                        stringResource(R.string.taste_mean, 1 + estimate.appreciation / 25.0)
                    else -> stringResource(R.string.taste_your_rating)
                })
            }
            if (expanded) BookTasteContent(vote, estimate, loading, rate)
        } else {
            QuireCard(Modifier.fillMaxWidth().padding(top = 16.dp)) { BookTasteContent(vote, estimate, loading, rate) }
        }
    }
}

@Composable
internal fun BookTasteContent(vote: Int?, estimate: TasteEstimate?, loading: Boolean = false, rate: (Int?) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.taste_your_rating), style = MaterialTheme.typography.titleMedium)
        Stars(vote) { rate(it) }
        if (vote != null) {
            Text(stringResource(R.string.taste_override), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { rate(null) }) { Text(stringResource(R.string.taste_remove)) }
        }
        if (loading) {
            Text(stringResource(R.string.taste_estimating), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        if (estimate == null || estimate.engagement == null && estimate.appreciation == null) {
            Text(stringResource(R.string.taste_insufficient), style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        estimate.engagement?.let { Score(R.string.taste_engagement, it) }
        estimate.appreciation?.let { Score(R.string.taste_appreciation, it) }
        Score(R.string.taste_confidence, estimate.confidence)
        var details by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { details = !details }) {
            Text(stringResource(if (details) R.string.common_show_less else R.string.taste_why))
        }
        if (details) {
            val locale = LocalConfiguration.current.locales[0]
            val language = estimate.language?.let { Locale.forLanguageTag(it.replace('_', '-')).getDisplayLanguage(locale) }
                ?.takeIf(String::isNotBlank)
            val difficulty = when (estimate.difficulty) {
                "light" -> stringResource(R.string.taste_light)
                "standard" -> stringResource(R.string.taste_standard)
                "advanced" -> stringResource(R.string.taste_advanced)
                else -> null
            }
            Text(listOfNotNull(stringResource(estimate.genre.label()), language, difficulty).joinToString(" · "),
                style = MaterialTheme.typography.labelLarge)
            estimate.reasons.forEach { Text("• " + stringResource(it.label()), style = MaterialTheme.typography.bodyMedium) }
            Text(stringResource(R.string.taste_calibration, estimate.calibrationCount), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.taste_confidence_hint), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Score(label: Int, value: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        val number = if (label == R.string.taste_appreciation) stringResource(R.string.taste_mean, 1 + value / 25.0)
            else stringResource(R.string.taste_score, value)
        Text(number, style = MaterialTheme.typography.labelLarge)
    }
    LinearProgressIndicator(progress = { value / 100f }, modifier = Modifier.fillMaxWidth())
}

internal fun TasteGenre.label() = when (this) {
    TasteGenre.FICTION -> R.string.taste_fiction
    TasteGenre.ESSAY -> R.string.taste_essay
    TasteGenre.MANUAL -> R.string.taste_manual
    TasteGenre.BIOGRAPHY -> R.string.taste_biography
    TasteGenre.PHILOSOPHY -> R.string.taste_philosophy
    TasteGenre.SCIENCE -> R.string.taste_science
    TasteGenre.HISTORY -> R.string.taste_history
    TasteGenre.REFERENCE -> R.string.taste_reference
    TasteGenre.OTHER -> R.string.taste_other
}

private fun TasteReason.label() = when (this) {
    TasteReason.INSUFFICIENT -> R.string.taste_insufficient
    TasteReason.RETURNS -> R.string.taste_returns
    TasteReason.PREFERRED -> R.string.taste_preferred
    TasteReason.LESS_CHOSEN -> R.string.taste_less_chosen
    TasteReason.LONG_SESSIONS -> R.string.taste_long_sessions
    TasteReason.SHORT_SESSIONS -> R.string.taste_short_sessions
    TasteReason.CONTINUITY -> R.string.taste_continuity
    TasteReason.INTERRUPTED -> R.string.taste_interrupted
    TasteReason.FINISHED -> R.string.taste_finished
    TasteReason.ABANDONED -> R.string.taste_abandoned
    TasteReason.PACE -> R.string.taste_pace
    TasteReason.NOTES -> R.string.taste_notes
    TasteReason.REREADING -> R.string.taste_rereading
    TasteReason.REFERENCE -> R.string.taste_consulted
    TasteReason.CALIBRATED -> R.string.taste_calibrated
}
