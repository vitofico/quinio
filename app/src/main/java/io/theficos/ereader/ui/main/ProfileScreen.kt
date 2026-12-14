package io.theficos.ereader.ui.main

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab as PageTab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.theficos.ereader.ui.taste.TasteProfile
import io.theficos.quire.R

internal enum class ProfilePage(@StringRes val title: Int) {
    STATISTICS(R.string.profile_statistics),
    TASTES(R.string.profile_tastes),
    RECOMMENDATIONS(R.string.profile_recommendations),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileScreen(
    contentPadding: PaddingValues,
    requestedPage: ProfilePage? = null,
    onPageHandled: () -> Unit = {},
    statistics: @Composable () -> Unit,
    recommendations: @Composable () -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf(ProfilePage.STATISTICS) }
    val page = requestedPage ?: selected
    LaunchedEffect(requestedPage) {
        if (requestedPage != null) {
            selected = requestedPage
            onPageHandled()
        }
    }
    val pages = rememberSaveableStateHolder()
    Column(Modifier.fillMaxSize().padding(contentPadding).consumeWindowInsets(contentPadding)) {
        Text(
            text = stringResource(R.string.profile_tab),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() },
        )
        PrimaryScrollableTabRow(
            selectedTabIndex = page.ordinal,
            containerColor = Color.Transparent,
            edgePadding = 0.dp,
        ) {
            ProfilePage.entries.forEach { option ->
                PageTab(
                    selected = page == option,
                    onClick = { selected = option },
                    text = { Text(stringResource(option.title), maxLines = 1) },
                )
            }
        }
        Box(Modifier.weight(1f)) {
            pages.SaveableStateProvider(page.name) {
                when (page) {
                    ProfilePage.STATISTICS -> statistics()
                    ProfilePage.TASTES -> Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    ) { TasteProfile() }
                    ProfilePage.RECOMMENDATIONS -> recommendations()
                }
            }
        }
    }
}
