package io.theficos.ereader.ui.catalogdetail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.theficos.ereader.ui.bookdetail.InsightSection
import io.theficos.ereader.ui.bookdetail.InsightUiState
import io.theficos.ereader.ui.components.BookDescription
import io.theficos.ereader.ui.components.catalogCoverRequest
import io.theficos.ereader.ui.components.BookHeader
import io.theficos.ereader.ui.components.SectionLabel
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.theficos.ereader.ui.components.CoverImage
import io.theficos.ereader.ui.bookdetail.InsightOrigin
import io.theficos.ereader.queue.QueueStore
import io.theficos.ereader.ui.library.recommendationQueue
import io.theficos.ereader.ui.rememberWebLinkOpener
import io.theficos.quire.R

/**
 * Pre-download book detail. Shows cover + title + author, the catalog entry's
 * own description, the same `InsightSection` the book-detail screen uses, and
 * a link to the catalog's own page when the OPDS entry exposed a web URL.
 *
 * Acquisition of this specific edition stays on the catalog tile. Related books
 * can be added to the reading queue from the insights below.
 */
@Composable
internal fun CatalogDetailScreen(
    queueStore: QueueStore,
    onOpenQueue: () -> Unit,
    viewModel: CatalogDetailViewModel,
    onBack: () -> Unit,
    /** Whose covers may come from memory, see [catalogCoverRequest]. */
    coverScope: String?,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val state by viewModel.state.collectAsState()
    val openLink = rememberWebLinkOpener()
    val pub = state.publication

    Box(modifier = Modifier.fillMaxSize().padding(contentPadding)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.common_back),
                    )
                }
            }

            BookHeader(
                coverSource = catalogCoverRequest(pub.coverUrl, coverScope),
                title = pub.title,
                author = pub.byline,
                series = null,
                modifier = Modifier.padding(vertical = 8.dp),
            )

            Spacer(Modifier.height(16.dp))

            if (!pub.description.isNullOrBlank()) {
                BookDescription(pub.description)
                Spacer(Modifier.height(16.dp))
            }

            if (state.insight !is InsightUiState.Hidden) {
                SectionLabel(stringResource(R.string.common_ai_insights))
                Spacer(Modifier.height(8.dp))
                InsightSection(
                    state = state.insight,
                    onRetry = viewModel::retry,
                    origin = InsightOrigin(recommendationQueue(queueStore, emptyList(), onOpenQueue), pub.title, pub.author),
                )
            }

            // Say why the page is bare rather than leaving the reader to guess
            // whether something failed to load.
            if (pub.description.isNullOrBlank() && state.insight is InsightUiState.Hidden) {
                Text(
                    text = stringResource(R.string.catalogdetail_this_catalog_didn_t_include_a_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(16.dp))

            // Footer: the book on the catalog's own site.
            pub.webUrl?.let { web ->
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = { openLink(web) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(
                        if (pub.calibreBookId != null) R.string.common_open_in_calibre_web
                        else R.string.catalogdetail_open_on_the_catalog_s_website,
                    ))
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
