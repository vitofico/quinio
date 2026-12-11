package io.theficos.ereader.ui.theme

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AppThemePreferencesStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = context.applicationContext
        .getSharedPreferences("app_theme_prefs", Context.MODE_PRIVATE)

    private val _flow = MutableStateFlow(prefs.readTheme())
    val flow: StateFlow<AppTheme> = _flow.asStateFlow()

    private val _backgroundStyle = MutableStateFlow(BackgroundStyle.fromStored(prefs.getString("background-style", null)))
    val backgroundStyle: StateFlow<BackgroundStyle> = _backgroundStyle.asStateFlow()

    fun updateBackgroundStyle(style: BackgroundStyle) {
        prefs.edit().putString("background-style", style.name).commit()
        _backgroundStyle.value = style
    }

    init {
        appContext.syncLaunchNightMode(_flow.value.mode)
    }

    fun update(theme: AppTheme) {
        // The platform may recreate the Activity when brightness changes; save before notifying it.
        prefs.edit().putTheme(theme).commit()
        _flow.value = theme
        appContext.syncLaunchNightMode(theme.mode)
    }
}

private const val KEY_MODE = "mode"
private const val KEY_FAMILY = "theme-family"
private const val KEY_LIGHT = "light"
private const val KEY_DARK = "dark"

/** The single choice saved before mode and palettes were separate. */
private const val KEY_LEGACY = "theme"

private fun SharedPreferences.readTheme(): AppTheme {
    val legacy = getString(KEY_LEGACY, null)
    val storedMode = getString(KEY_MODE, null)
    val mode = ThemeMode.entries.firstOrNull { it.name == storedMode } ?: when (legacy) {
        "LIGHT", "SAGE" -> ThemeMode.LIGHT
        "DARK", "MIDNIGHT" -> ThemeMode.DARK
        else -> ThemeMode.SYSTEM
    }
    val storedFamily = getString(KEY_FAMILY, null)
    ThemeFamily.entries.firstOrNull { it.name == storedFamily }?.let { return AppTheme(mode, it) }

    val savedLight = getString(KEY_LIGHT, null)
    val savedDark = getString(KEY_DARK, null)
    val light = when (savedLight) {
        "SAGE", "MIDNIGHT_LIGHT" -> ThemeFamily.AEGEAN
        else -> ThemeFamily.entries.firstOrNull { it.light.name == savedLight }
    } ?: when (legacy) {
        "SAGE" -> ThemeFamily.AEGEAN
        "LIGHT" -> ThemeFamily.PAPER_INK
        else -> null
    }
    val dark = when (savedDark) {
        "MIDNIGHT" -> ThemeFamily.AEGEAN
        else -> ThemeFamily.entries.firstOrNull { it.dark.name == savedDark }
    } ?: when (legacy) {
        "MIDNIGHT" -> ThemeFamily.AEGEAN
        "DARK" -> ThemeFamily.PAPER_INK
        else -> null
    }
    // Keep the visible palette for a fixed mode. In System, Aegean replaces either retired variant.
    val family = when (mode) {
        ThemeMode.DARK -> dark ?: light
        ThemeMode.LIGHT -> light ?: dark
        ThemeMode.SYSTEM -> if (light == ThemeFamily.AEGEAN || dark == ThemeFamily.AEGEAN) {
            ThemeFamily.AEGEAN
        } else {
            light ?: dark
        }
    } ?: ThemeFamily.PAPER_INK
    val theme = AppTheme(mode, family)
    if (legacy != null || savedLight != null || savedDark != null) {
        edit().putTheme(theme).apply()
    }
    return theme
}

private fun SharedPreferences.Editor.putTheme(theme: AppTheme) = this
    .putString(KEY_MODE, theme.mode.name)
    .putString(KEY_FAMILY, theme.family.name)
    .remove(KEY_LIGHT)
    .remove(KEY_DARK)
    .remove(KEY_LEGACY)
