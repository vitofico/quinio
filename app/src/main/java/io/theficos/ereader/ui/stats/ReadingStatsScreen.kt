package io.theficos.ereader.ui.stats

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.theficos.ereader.data.library.LibraryStatsResponse
import io.theficos.ereader.ui.components.LabeledCheckbox
import io.theficos.ereader.ui.components.QuireCard
import io.theficos.ereader.ui.components.QuireLoading
import io.theficos.ereader.ui.components.SectionLabel
import io.theficos.ereader.ui.settings.SettingsSwitchRow
import io.theficos.ereader.ui.taste.BookTaste
import io.theficos.ereader.ui.themeLabel
import io.theficos.quire.R
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadingStatsScreen(viewModel: ReadingStatsViewModel, onBack: (() -> Unit)? = null) {
    LaunchedEffect(Unit) { viewModel.loadLibrary() }
    val state by viewModel.state.collectAsState()
    val library by viewModel.library.collectAsState()
    val activity by viewModel.activity.collectAsState()
    ActivityRefresh(activity.enabled, viewModel::refreshActivity)
    val target by viewModel.clearTarget.collectAsState(initial = null)
    val clearFailed by viewModel.clearFailed.collectAsState()
    var pending by remember(target) { mutableStateOf<StatsClearTarget?>(null) }
    val requestClear = target?.let { captured -> { pending = captured } }
    val content: @Composable (PaddingValues) -> Unit = { padding ->
        val current = state
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            if (current == null) QuireLoading(Modifier.align(Alignment.Center))
            else StatsContent(
                current, library, onRetryLibrary = viewModel::loadLibrary,
                onRange = viewModel::selectRange,
                onClear = requestClear.takeIf { onBack == null },
            )
        }
    }
    if (onBack == null) content(PaddingValues(0.dp))
    else Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.stats_title), modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    if (state?.stats?.isEmpty == false && requestClear != null) ClearMenu(requestClear)
                },
            )
        },
        content = content,
    )
    pending?.let { captured ->
        ClearStatisticsDialog(
            synced = captured.synced,
            onConfirm = {
                pending = null
                viewModel.clear(captured)
            },
            onDismiss = { pending = null },
        )
    }
    if (clearFailed) ClearStatisticsError(viewModel::dismissClearError)
}

@Composable
internal fun ClearStatisticsError(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(stringResource(R.string.stats_clear_failed)) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) }
        },
    )
}

@Composable
internal fun ClearStatisticsDialog(onConfirm: () -> Unit, onDismiss: () -> Unit, synced: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.stats_clear_title)) },
        text = { Text(stringResource(if (synced) R.string.stats_sync_clear_body else R.string.stats_clear_body)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.stats_clear_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun EmptyStats() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.stats_empty_title), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.stats_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RecordingOffNote() {
    Text(
        stringResource(
            R.string.stats_recording_off,
            stringResource(R.string.common_settings) + " → " + stringResource(R.string.settings_habits),
            stringResource(R.string.settings_record_stats),
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun ClearMenu(onClear: () -> Unit) {
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menuOpen = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.common_more))
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.stats_clear)) },
                onClick = { menuOpen = false; onClear() },
            )
        }
    }
}

@Composable
internal fun ActivitySyncSettings(sync: ReadingActivitySync) {
    val activity by sync.state.collectAsState()
    if (activity.owner == null) return
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSwitchRow(
            title = stringResource(R.string.stats_sync_title),
            description = stringResource(R.string.stats_sync_description),
            checked = activity.enabled,
            enabled = !activity.busy,
            onCheckedChange = { enabled -> scope.launch { sync.setEnabled(enabled) } },
        )
        if (activity.failed) {
            Text(stringResource(R.string.stats_sync_error), color = MaterialTheme.colorScheme.error)
            if (activity.enabled) TextButton(onClick = sync::refresh) { Text(stringResource(R.string.common_retry)) }
        }
    }
}

/** Refreshes on arrival and, while activity sync is on, every minute the app stays on screen. */
@Composable
internal fun ActivityRefresh(syncing: Boolean, refresh: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(syncing, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            refresh()
            while (syncing) {
                delay(60_000)
                refresh()
            }
        }
    }
}

@Composable
private fun StatsContent(
    state: ReadingStatsUiState,
    library: LibraryStatsUiState,
    onRetryLibrary: () -> Unit,
    onRange: (ReadingRange) -> Unit,
    onClear: (() -> Unit)?,
) {
    val stats = state.period
    val goals = LocalContext.current.getSharedPreferences("reading_goals", 0)
    val streaks = goals.getBoolean("streaks", true)
    val locale = LocalConfiguration.current.locales[0]
    LazyColumn(
        modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (!state.recording) item { RecordingOffNote() }
        if (state.stats.isEmpty) item { EmptyStats() }
        else item { ReadingTimeCard(stats, locale, state.range, onRange, onClear) }
        val weekly = goals.getBoolean("weekly", false)
        val minutes = goals.getString(if (weekly) "weekMinutes" else "dayMinutes", null)?.toIntOrNull() ?: 0
        if (minutes > 0) item {
            GoalProgress(state.stats, state.recording, weekly, minutes)
        }
        if (streaks && !state.stats.isEmpty) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TileRow(
                    stringResource(R.string.stats_current_streak) to
                        pluralStringResource(R.plurals.stats_days, stats.currentStreak, stats.currentStreak),
                    stringResource(R.string.stats_longest_streak) to
                        pluralStringResource(R.plurals.stats_days, stats.longestStreak, stats.longestStreak),
                )
                Note(stringResource(R.string.stats_streak_note))
            }
        }
        // The entire library's count remains meaningful even before any session has been recorded.
        val lifetime = state.stats.isEmpty || state.range == ReadingRange.ALL
        val finished = if (lifetime) state.stats.booksFinished else stats.booksFinished
        if (finished > 0 && (!lifetime || library !is LibraryStatsUiState.Ready)) {
            item { CountRow(stringResource(R.string.stats_books_finished), finished) }
        }
        if (!stats.isEmpty) {
            item { WhenYouReadCard(stats, locale) }
            item { SpeedCard(stats, locale) }
        }
        if (library != LibraryStatsUiState.NoServer) item { LibraryCard(library, onRetryLibrary) }
        if (!stats.isEmpty) {
            item { Heading(stringResource(R.string.stats_books)) }
            items(stats.books, key = { it.bookKey }) { BookCard(it, locale) }
        }
    }
}

@Composable
private fun Heading(text: String) {
    SectionLabel(text)
}

@Composable
private fun TileRow(vararg tiles: Pair<String, String>) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        tiles.forEach { (label, value) ->
            QuireCard(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Column {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadingTimeCard(
    stats: ReadingStats, locale: Locale, range: ReadingRange, onRange: (ReadingRange) -> Unit, onClear: (() -> Unit)?,
) {
    val chart = remember(stats, range) { stats.chart(range) }
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Heading(stringResource(R.string.stats_reading_time)) }
                if (onClear != null) ClearMenu(onClear)
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ReadingRange.entries.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = range == option,
                        onClick = { onRange(option) },
                        shape = SegmentedButtonDefaults.itemShape(index, ReadingRange.entries.size),
                        icon = {},
                    ) {
                        Text(when (option) {
                            ReadingRange.WEEK -> pluralStringResource(R.plurals.stats_days, 7, 7)
                            ReadingRange.MONTH -> pluralStringResource(R.plurals.stats_days, 30, 30)
                            ReadingRange.YEAR -> stringResource(R.string.stats_range_year)
                            ReadingRange.ALL -> stringResource(R.string.stats_range_all)
                        }, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Note(stringResource(R.string.stats_period_total))
                Text(formatDuration(stats.totalSeconds, locale), style = MaterialTheme.typography.headlineMedium)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Note(stringResource(R.string.stats_daily_average))
                    val average = if (stats.totalSeconds > 0 && chart.averageSeconds < 30) {
                        "< " + formatDuration(60L, locale)
                    } else formatDuration(chart.averageSeconds, locale)
                    Text(average, style = MaterialTheme.typography.titleMedium)
                }
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Note(stringResource(R.string.stats_active_days))
                    Text(chart.activeDays.toString(), style = MaterialTheme.typography.titleMedium)
                }
            }
            val dayFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
            val best = chart.bars.maxBy { it.second }
            val labels = chart.bars.mapIndexed { i, (day, _) ->
                val every = (chart.bars.size + 4) / 5
                when {
                    chart.unit == BarUnit.DAY && range == ReadingRange.WEEK ->
                        day.dayOfWeek.getDisplayName(TextStyle.NARROW, locale)
                    chart.unit == BarUnit.MONTH && chart.bars.size <= 12 ->
                        day.month.getDisplayName(TextStyle.NARROW, locale)
                    (chart.bars.lastIndex - i) % every != 0 -> ""
                    chart.unit == BarUnit.DAY -> day.dayOfMonth.toString()
                    chart.unit == BarUnit.MONTH -> day.format(DateTimeFormatter.ofPattern("M/yy", locale))
                    else -> day.year.toString()
                }
            }
            val bestLabel = when (chart.unit) {
                BarUnit.DAY -> dayFormat.format(best.first)
                BarUnit.MONTH -> best.first.format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
                BarUnit.YEAR -> best.first.year.toString()
            }
            val description = periodDescription(
                stats.totalSeconds, bestLabel, best.second,
                when (range) {
                    ReadingRange.WEEK -> R.string.stats_week_description
                    ReadingRange.MONTH -> R.string.stats_month_description
                    ReadingRange.YEAR -> R.string.stats_year_description
                    ReadingRange.ALL -> R.string.stats_all_description
                },
                locale,
            )
            if (stats.totalSeconds == 0L) Note(description)
            else BarChart(values = chart.bars.map { it.second }, labels = labels, description = description)
        }
    }
}

@Composable
private fun periodDescription(total: Long, best: String, bestSeconds: Long, template: Int, locale: Locale): String =
    if (total <= 0) stringResource(R.string.stats_no_reading_in_period)
    else stringResource(
        template,
        formatDuration(total, locale, wide = true),
        best,
        formatDuration(bestSeconds, locale, wide = true),
    )

@Composable
private fun WhenYouReadCard(stats: ReadingStats, locale: Locale) {
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Heading(stringResource(R.string.stats_when_you_read))
            Text(stringResource(R.string.stats_by_hour), style = MaterialTheme.typography.titleSmall)
            // The device's 12 or 24 hour setting, in the locale's own pattern.
            val is24 = DateFormat.is24HourFormat(LocalContext.current)
            fun pattern(skeleton: String) =
                DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
            val timeFormat = pattern(if (is24) "Hm" else "hma")
            val hourFormat = pattern(if (is24) "H" else "ha")
            val peakHour = stats.byHour.indices.maxBy { stats.byHour[it] }
            BarChart(
                values = stats.byHour,
                labels = stats.byHour.indices.map { if (it % 6 == 0) hourFormat.format(LocalTime.of(it, 0)) else "" },
                description = stringResource(
                    R.string.stats_hour_description,
                    timeFormat.format(LocalTime.of(peakHour, 0)),
                    timeFormat.format(LocalTime.of((peakHour + 1) % 24, 0)),
                    formatDuration(stats.byHour[peakHour], locale, wide = true),
                ),
                barHeight = 96.dp,
            )
            Text(stringResource(R.string.stats_by_weekday), style = MaterialTheme.typography.titleSmall)
            val days = (0 until 7).map { stats.firstDayOfWeek.plus(it.toLong()) }
            val values = days.map { stats.byWeekday[it.value - 1] }
            val peak = days[values.indices.maxBy { values[it] }]
            BarChart(
                values = values,
                labels = days.map { it.getDisplayName(TextStyle.NARROW, locale) },
                description = stringResource(
                    R.string.stats_weekday_description,
                    peak.getDisplayName(TextStyle.FULL_STANDALONE, locale),
                    formatDuration(stats.byWeekday[peak.value - 1], locale, wide = true),
                ),
                barHeight = 96.dp,
            )
        }
    }
}

@Composable
private fun wpmText(wpm: Double): String {
    val rounded = wpm.roundToInt()
    return stringResource(R.string.reader_text_units_per_minute, rounded)
}

@Composable
private fun SpeedCard(stats: ReadingStats, locale: Locale) {
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Heading(stringResource(R.string.stats_speed))
            val overall = stats.wordsPerMinute
            Text(
                if (overall == null) stringResource(R.string.stats_speed_unknown)
                else stringResource(R.string.stats_average_speed, wpmText(overall)),
                style = MaterialTheme.typography.titleMedium,
            )
            if (stats.weeklySpeed.any { it.wordsPerMinute != null }) {
                Text(stringResource(R.string.stats_speed_trend), style = MaterialTheme.typography.titleSmall)
                val dayFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
                val description = stats.weeklySpeed.map { week ->
                    val start = dayFormat.format(week.weekStart)
                    week.wordsPerMinute?.let { stringResource(R.string.stats_speed_week, start, wpmText(it)) }
                        ?: stringResource(R.string.stats_speed_week_unknown, start)
                }.joinToString("; ")
                BarChart(
                    values = stats.weeklySpeed.map { it.wordsPerMinute?.roundToInt()?.toLong() ?: 0L },
                    labels = stats.weeklySpeed.map { it.weekStart.dayOfMonth.toString() },
                    description = "${stringResource(R.string.stats_speed_trend)}. $description",
                    barHeight = 96.dp,
                )
            }
            Note(stringResource(R.string.reader_pace_uncertainty))
        }
    }
}

@Composable
private fun BookCard(book: BookStats, locale: Locale) {
    QuireCard(modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(book.title, style = MaterialTheme.typography.titleMedium)
            book.author?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val line = listOfNotNull(
                formatDuration(book.seconds, locale),
                pluralStringResource(R.plurals.stats_sessions, book.sessions, book.sessions),
                book.wordsPerMinute?.let { wpmText(it) },
            ).joinToString(" · ")
            Text(line, style = MaterialTheme.typography.bodyMedium)
            BookTaste(book.bookKey, compact = true)
            book.secondsLeft?.let {
                Text(
                    stringResource(R.string.stats_time_left, formatDuration(it, locale, rough = true)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun LibraryCard(library: LibraryStatsUiState, onRetry: () -> Unit) {
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Heading(stringResource(R.string.stats_library))
            when (library) {
                LibraryStatsUiState.Loading -> Note(stringResource(R.string.common_loading))
                is LibraryStatsUiState.Error -> {
                    Text(library.message.asString(), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.common_retry)) }
                }
                is LibraryStatsUiState.Ready -> LibraryFigures(library.stats)
                LibraryStatsUiState.NoServer -> Unit
            }
        }
    }
}

@Composable
private fun LibraryFigures(stats: LibraryStatsResponse) {
    Note(stringResource(R.string.stats_library_note))
    FigureRow(
        stringResource(R.string.common_books_2) to stats.totalBooks,
        stringResource(R.string.common_finished_2) to stats.finishedCount,
    )
    FigureRow(
        stringResource(R.string.common_reading) to stats.inProgressCount,
        stringResource(R.string.common_abandoned) to stats.abandonedCount,
    )
    Text(stringResource(R.string.common_top_authors_2), style = MaterialTheme.typography.titleSmall)
    if (stats.topAuthors.isEmpty()) Note(stringResource(R.string.library_no_authors_yet_add_books_to_your))
    stats.topAuthors.forEach { CountRow(it.name, it.count) }
    Text(stringResource(R.string.common_top_themes_2), style = MaterialTheme.typography.titleSmall)
    Note(stringResource(R.string.stats_themes_note))
    if (stats.topThemes.isEmpty()) Note(stringResource(R.string.library_no_themes_yet_open_a_book_to))
    stats.topThemes.forEach { CountRow(themeLabel(it.theme), it.count) }
}

@Composable
private fun FigureRow(vararg figures: Pair<String, Int>) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        figures.forEach { (label, value) ->
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value.toString(), style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
private fun CountRow(name: String, count: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(count.toString(), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun GoalProgress(stats: ReadingStats, recording: Boolean, weekly: Boolean, minutes: Int) {
    val done = (if (weekly) stats.weekSeconds else stats.todaySeconds) / 60
    QuireCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Heading(stringResource(R.string.goal_local))
            if (!recording) Note(stringResource(R.string.goal_paused))
            else {
                Note(stringResource(if (weekly) R.string.stats_last_week else R.string.stats_today))
                Text(stringResource(R.string.goal_progress, done, minutes))
                if (done >= minutes) Note(stringResource(R.string.goal_met))
            }
        }
    }
}

@Composable
internal fun ReadingGoalSettings() {
    val prefs = LocalContext.current.getSharedPreferences("reading_goals", 0)
    var weekly by remember { mutableStateOf(prefs.getBoolean("weekly", false)) }
    var streaks by remember { mutableStateOf(prefs.getBoolean("streaks", true)) }
    val key = if (weekly) "weekMinutes" else "dayMinutes"
    var target by remember(key) { mutableStateOf(prefs.getString(key, "").orEmpty()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Heading(stringResource(R.string.goal_local))
        LabeledCheckbox(stringResource(R.string.goal_week), weekly) {
            weekly = it
            prefs.edit().putBoolean("weekly", it).apply()
        }
        OutlinedTextField(
            value = target,
            onValueChange = { next ->
                if (next.length <= 5 && next.all(Char::isDigit)) {
                    target = next
                    prefs.edit().putString(key, next).apply()
                }
            },
            label = { Text(stringResource(R.string.goal_minutes)) },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
            ),
        )
        LabeledCheckbox(stringResource(R.string.goal_streaks), streaks) {
            streaks = it
            prefs.edit().putBoolean("streaks", it).apply()
        }
    }
}
