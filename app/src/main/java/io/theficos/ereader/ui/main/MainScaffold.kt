package io.theficos.ereader.ui.main

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.theficos.ereader.ui.components.ArtworkBackground
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.theficos.quire.R

enum class Tab(@StringRes val label: Int, val icon: ImageVector) {
    LIBRARY(R.string.common_library_2, Icons.Outlined.LibraryBooks),
    CATALOG(R.string.common_catalog, Icons.Outlined.Storefront),
    PROFILE(R.string.profile_tab, Icons.Outlined.Person),
    SETTINGS(R.string.common_settings, Icons.Outlined.Settings),
}

@Composable
fun MainScaffold(
    initial: Tab = Tab.LIBRARY,
    /** A tab to switch to once, such as the catalog a notification opened. */
    requestedTab: Tab? = null,
    onTabRequestHandled: () -> Unit = {},
    stateOwner: String = "",
    content: @Composable (Tab, PaddingValues) -> Unit,
) {
    // rememberSaveable so the selected tab survives a navigation push to a
    // detail screen + popBackStack: returning from catalog-detail should land
    // back on the Catalog tab, not reset to the default LIBRARY.
    var current by rememberSaveable { mutableStateOf(initial) }
    LaunchedEffect(requestedTab) {
        if (requestedTab != null) {
            current = requestedTab
            onTabRequestHandled()
        }
    }
    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        bottomBar = {
            NavigationBar {
                Tab.values().forEach { tab ->
                    NavigationBarItem(
                        selected = current == tab,
                        onClick = { current = tab },
                        icon = { Icon(tab.icon, contentDescription = stringResource(tab.label)) },
                        label = { Text(stringResource(tab.label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            ArtworkBackground(Modifier.matchParentSize().padding(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()))
            // Restore each tab on return, but discard searches and dialogs when the account changes.
            key(stateOwner) {
                val tabs = rememberSaveableStateHolder()
                tabs.SaveableStateProvider(current.name) { content(current, padding) }
            }
        }
    }
}
