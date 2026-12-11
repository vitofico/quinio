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
private const val KEY_LIGHT = "light"
private const val KEY_DARK = "dark"

/** The single choice saved before mode and palettes were separate. */
private const val KEY_LEGACY = "theme"

private fun SharedPreferences.readTheme(): AppTheme {
    val mode = getString(KEY_MODE, null)
    val baseline = legacyTheme(getString(KEY_LEGACY, null))
    val theme = AppTheme(
        mode = ThemeMode.entries.firstOrNull { it.name == mode } ?: baseline.mode,
        light = palette(getString(KEY_LIGHT, null), dark = false) ?: baseline.light,
        dark = palette(getString(KEY_DARK, null), dark = true) ?: baseline.dark,
    )
    if (mode == null) {
        edit().putTheme(theme).remove(KEY_LEGACY).apply()
    }
    return theme
}

/** A saved palette of the right brightness, including the former Sage choice. */
private fun palette(name: String?, dark: Boolean): Palette? {
    val storedName = if (name == "SAGE") Palette.MIDNIGHT_LIGHT.name else name
    return Palette.entries.firstOrNull { it.name == storedName && it.isDark == dark }
}

/** Map the former single picker to the current palette and mode settings. */
private fun legacyTheme(name: String?): AppTheme = when (name) {
    "SYSTEM" -> AppTheme(light = Palette.PAPER, dark = Palette.INK)
    "LIGHT" -> AppTheme(mode = ThemeMode.LIGHT, light = Palette.PAPER, dark = Palette.INK)
    "DARK" -> AppTheme(mode = ThemeMode.DARK, light = Palette.PAPER, dark = Palette.INK)
    "SAGE" -> AppTheme(mode = ThemeMode.LIGHT, light = Palette.MIDNIGHT_LIGHT, dark = Palette.INK)
    "MIDNIGHT" -> AppTheme(mode = ThemeMode.DARK, light = Palette.PAPER, dark = Palette.MIDNIGHT)
    else -> AppTheme()
}

private fun SharedPreferences.Editor.putTheme(theme: AppTheme) = this
    .putString(KEY_MODE, theme.mode.name)
    .putString(KEY_LIGHT, theme.light.name)
    .putString(KEY_DARK, theme.dark.name)
