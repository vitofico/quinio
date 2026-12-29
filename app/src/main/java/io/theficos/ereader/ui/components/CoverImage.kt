package io.theficos.ereader.ui.components

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.CachePolicy
import coil.request.ImageRequest

private val FallbackPalettes = listOf(
    Color(0xFF7A2E2A) to Color(0xFF4A1A18),  // oxblood
    Color(0xFF3B5A4A) to Color(0xFF1F3B2C),  // forest
    Color(0xFF1F2B4A) to Color(0xFF0F1530),  // ink
    Color(0xFF6A4A2A) to Color(0xFF3F2A18),  // tobacco
)

/** Paper-coloured initials: the gradients above are dark in every app theme, unlike onPrimary. */
private val FallbackInitials = Color(0xFFF5EFE3)

@Composable
fun CoverImage(
    source: Any?,
    title: String,
    author: String?,
    modifier: Modifier = Modifier,
    /**
     * What a screen reader says for the cover: the title, plus any note on where it came from. Beside
     * the title in one tile, only that note, or null for none, so the title is not said twice.
     */
    contentDescription: String? = title,
) {
    val initials = remember(title, author) { computeInitials(title, author) }
    val palette = remember(title) {
        FallbackPalettes[(title.hashCode() and 0x7FFFFFFF) % FallbackPalettes.size]
    }
    val shape = RoundedCornerShape(4.dp)

    Box(
        modifier = modifier.clip(shape),
        contentAlignment = Alignment.Center,
    ) {
        // Beneath the image rather than in its slots: subcomposing every cover slows the grids.
        var loaded by remember(source) { mutableStateOf(false) }
        if (!loaded) {
            Fallback(
                initials,
                palette,
                // The initials are a drawing. With a source, the image below carries the description.
                Modifier.clearAndSetSemantics {
                    if (source == null && contentDescription != null) {
                        this.contentDescription = contentDescription
                        role = Role.Image
                    }
                },
            )
        }
        if (source != null) {
            AsyncImage(
                model = source,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onState = { loaded = it is AsyncImagePainter.State.Success },
            )
        }
    }
}

@Composable
private fun Fallback(initials: String, palette: Pair<Color, Color>, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(palette.first, palette.second),
                    start = Offset(0f, 0f),
                    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
                )
            ),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = initials,
            style = MaterialTheme.typography.displaySmall.copy(
                color = FallbackInitials,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                lineHeight = TextUnit.Unspecified,
            ),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = 36.sp, stepSize = 1.sp),
            modifier = Modifier.padding(4.dp),
        )
    }
}

private fun computeInitials(title: String, author: String?): String {
    val source = author?.takeIf { it.isNotBlank() } ?: title
    val parts = source.trim().split(Regex("\\s+"))
    return when {
        parts.isEmpty() -> "·"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> (parts.first().firstOrNull()?.toString().orEmpty() +
                 parts.last().firstOrNull()?.toString().orEmpty()).uppercase()
    }
}

/**
 * Whose covers may be shown again from memory: one address can return different images for
 * different logins. Null without an account or a catalog login to tell them apart by.
 */
internal fun catalogCoverScope(owner: String, catalogKey: String?): String? =
    catalogKey?.takeIf { owner.isNotEmpty() }?.let { "$owner\u0000$it" }

@Composable
internal fun catalogCoverRequest(url: String?, scope: String?): ImageRequest? {
    val context = LocalContext.current
    return remember(context, url, scope) { url?.let { catalogCover(context, it, scope) } }
}

/** Never on disk, which outlives a login, and in memory only under its [scope]. */
internal fun catalogCover(context: Context, url: String, scope: String?): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .diskCachePolicy(CachePolicy.DISABLED)
        .apply {
            if (scope == null) memoryCachePolicy(CachePolicy.DISABLED)
            else memoryCacheKey("$scope\u0000$url")
        }
        .build()
