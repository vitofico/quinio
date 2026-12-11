package io.theficos.ereader.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.theficos.ereader.reader.ReaderTheme
import io.theficos.ereader.ui.components.CURVES_BACKGROUND_ALPHA
import kotlin.math.max
import kotlin.math.min
import org.junit.Test

class AppThemeTest {
    @Test fun `system follows the device and fixed modes preserve the family's variant`() {
        ThemeFamily.entries.forEach { family ->
            val system = AppTheme(family = family)
            assertThat(system.palette(systemDark = false)).isEqualTo(family.light)
            assertThat(system.palette(systemDark = true)).isEqualTo(family.dark)
            listOf(false, true).forEach { deviceDark ->
                assertThat(system.copy(mode = ThemeMode.LIGHT).palette(deviceDark)).isEqualTo(family.light)
                assertThat(system.copy(mode = ThemeMode.DARK).palette(deviceDark)).isEqualTo(family.dark)
            }
        }
    }

    @Test fun `the defaults are Paper and Ink following the system`() {
        val theme = AppTheme()
        assertThat(theme).isEqualTo(AppTheme(ThemeMode.SYSTEM, ThemeFamily.PAPER_INK))
        assertThat(theme.palette(systemDark = false).colors.background).isEqualTo(Color(0xFFF8F4EC))
        assertThat(theme.palette(systemDark = true).colors.background).isEqualTo(Color(0xFF1A1612))
    }

    @Test fun `the reader's chrome takes the page colour and the palette of its brightness`() {
        val theme = AppTheme(mode = ThemeMode.DARK, family = ThemeFamily.AEGEAN)
        ReaderTheme.entries.forEach { page ->
            val colors = theme.readerColors(page)
            val palette = if (page.isDark) Palette.AEGEAN_DARK else Palette.AEGEAN_LIGHT
            assertWithMessage("$page surface").that(colors.surface).isEqualTo(Color(page.pageBackground))
            assertWithMessage("$page background").that(colors.background).isEqualTo(Color(page.pageBackground))
            assertWithMessage("$page primary").that(colors.primary).isEqualTo(palette.colors.primary)
        }
    }

    @Test fun `every palette declares its brightness truthfully`() {
        Palette.entries.forEach { palette ->
            assertWithMessage("$palette").that(palette.colors.surface.luminance() < 0.5f).isEqualTo(palette.isDark)
        }
    }

    @Test fun `every palette keeps text readable on its surfaces and controls`() {
        Palette.entries.forEach { palette ->
            val colors = palette.colors
            val surfaces = listOf(
                colors.surface,
                colors.surfaceDim,
                colors.surfaceBright,
                colors.surfaceContainerLowest,
                colors.surfaceContainerLow,
                colors.surfaceContainer,
                colors.surfaceContainerHigh,
            )
            val pairs = listOf(
                "onBackground" to (colors.onBackground to colors.background),
                "onPrimary" to (colors.onPrimary to colors.primary),
                "onPrimaryContainer" to (colors.onPrimaryContainer to colors.primaryContainer),
                "onSecondary" to (colors.onSecondary to colors.secondary),
                "onSecondaryContainer" to (colors.onSecondaryContainer to colors.secondaryContainer),
                "onTertiary" to (colors.onTertiary to colors.tertiary),
                "onTertiaryContainer" to (colors.onTertiaryContainer to colors.tertiaryContainer),
                "inverseOnSurface" to (colors.inverseOnSurface to colors.inverseSurface),
            ) + (surfaces + colors.surfaceContainerHighest).flatMap { surface ->
                listOf(
                    "onSurface" to (colors.onSurface to surface),
                    "onSurfaceVariant" to (colors.onSurfaceVariant to surface),
                    "section label" to (colors.secondary to surface),
                )
            } + surfaces.map { "primary as text" to (colors.primary to it) }

            pairs.forEach { (name, pair) ->
                assertWithMessage("$palette $name").that(contrastRatio(pair.first, pair.second)).isAtLeast(4.5)
            }
            // A text field's border has to be seen to be found.
            assertWithMessage("$palette outline").that(contrastRatio(colors.outline, colors.surface)).isAtLeast(3.0)
        }
    }

    @Test fun `ambient artwork preserves text contrast in every palette`() {
        Palette.entries.forEach { palette ->
            val colors = palette.colors
            val strongestInk = colors.primary.copy(alpha = CURVES_BACKGROUND_ALPHA).compositeOver(colors.background)
            listOf(colors.onBackground, colors.onSurfaceVariant, colors.primary, colors.secondary).forEach { text ->
                assertWithMessage("$palette text over artwork").that(contrastRatio(text, strongestInk)).isAtLeast(4.5)
            }
        }
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val first = a.luminance().toDouble()
        val second = b.luminance().toDouble()
        return (max(first, second) + 0.05) / (min(first, second) + 0.05)
    }
}
