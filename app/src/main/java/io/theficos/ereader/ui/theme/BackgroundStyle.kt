package io.theficos.ereader.ui.theme

import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import io.theficos.quire.R

/** Independent of the app palette and the reader's page colours. */
enum class BackgroundStyle(@StringRes val label: Int) {
    ORIGINAL(R.string.background_original),
    CURVES(R.string.background_curves),
    PLAIN(R.string.background_plain),
    ;

    companion object {
        fun fromStored(value: String?): BackgroundStyle =
            // Older versions saved both appearances as ARTWORK. Keep the original in that case.
            entries.firstOrNull { it.name == value } ?: ORIGINAL
    }
}

val LocalBackgroundStyle = staticCompositionLocalOf { BackgroundStyle.ORIGINAL }
