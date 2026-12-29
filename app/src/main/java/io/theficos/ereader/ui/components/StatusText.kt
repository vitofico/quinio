package io.theficos.ereader.ui.components

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import io.theficos.quire.R

/** The outcome of something the reader started, an error by default. A screen reader says it when it appears. */
@Composable
fun StatusText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = MaterialTheme.colorScheme.error,
) {
    Text(text, modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = color, style = style)
}

/** Says that something is loading: on its own a screen reader leaves an endless indicator without a name. */
@Composable
fun Modifier.loadingLabel(): Modifier {
    val label = stringResource(R.string.common_loading)
    return semantics {
        contentDescription = label
        liveRegion = LiveRegionMode.Polite
    }
}
