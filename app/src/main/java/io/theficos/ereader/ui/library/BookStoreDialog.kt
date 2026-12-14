package io.theficos.ereader.ui.library

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.theficos.ereader.queue.BookStore
import io.theficos.ereader.queue.QueueItem
import io.theficos.ereader.queue.storeCountry
import io.theficos.ereader.queue.storeQuery
import io.theficos.ereader.queue.storesFor
import io.theficos.quire.R
import java.util.Locale

private val languages = listOf("en", "it", "es", "fr", "de")
private val countries = listOf("IT", "ES", "FR", "DE", "US", "GB")

private fun languageCode(tag: String?): String? = when (val code = tag?.lowercase()?.substringBefore('-')?.substringBefore('_')) {
    "eng" -> "en"
    "ita" -> "it"
    "spa" -> "es"
    "fra", "fre" -> "fr"
    "deu", "ger" -> "de"
    else -> code?.takeIf { it in languages }
}

private fun BookStore.hint() = when (this) {
    BookStore.KOBO -> R.string.book_stores_kobo
    BookStore.EBOOKS -> R.string.book_stores_ebooks
    BookStore.UNILIBRO -> R.string.book_stores_unilibro
    BookStore.CASA -> R.string.book_stores_casa
    BookStore.EPAGINE -> R.string.book_stores_epagine
    BookStore.THALIA -> R.string.book_stores_thalia
    BookStore.AMAZON -> R.string.book_stores_amazon
}

@Composable
private fun StoreSelector(
    label: String,
    value: String,
    choices: List<String>,
    display: (String) -> String,
    select: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(
            onClick = { open = true },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelSmall)
                Text(display(value))
            }
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { code ->
                DropdownMenuItem(text = { Text(display(code)) }, onClick = { open = false; select(code) })
            }
        }
    }
}

@Composable
internal fun BookStoreDialog(item: QueueItem, onImport: () -> Unit, onDismiss: () -> Unit, onOpened: (List<String>) -> Unit) {
    val locales = LocalConfiguration.current.locales
    val locale = locales[0]
    val browser = LocalUriHandler.current
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    var copied by remember(item.id) { mutableStateOf(false) }
    var language by rememberSaveable(item.id) {
        mutableStateOf(languageCode(item.edition?.language) ?: languageCode(locale.language) ?: "en")
    }
    var country by rememberSaveable(item.id) {
        val region = (0 until locales.size()).map { locales[it].country }.firstOrNull { it in countries }
        mutableStateOf(storeCountry(region.orEmpty()))
    }
    var all by rememberSaveable(item.id) { mutableStateOf(false) }
    var failed by remember { mutableStateOf<BookStore?>(null) }
    val stores = remember(language) { storesFor(language) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.book_stores_action)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column {
                    Text(item.title, style = MaterialTheme.typography.titleMedium)
                    item.author?.takeIf(String::isNotBlank)?.let { Text(it) }
                }
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.book_stores_unknown), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.book_stores_guide), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        StoreSelector(stringResource(R.string.book_stores_language), language, languages,
                            { Locale.forLanguageTag(it).getDisplayLanguage(locale) }) { language = it; failed = null }
                    }
                    Box(Modifier.weight(1f)) {
                        StoreSelector(stringResource(R.string.book_stores_country), country, countries,
                            { Locale.Builder().setRegion(it).build().getDisplayCountry(locale) }) { country = it; failed = null }
                    }
                }
                Text(stringResource(R.string.book_stores_privacy), style = MaterialTheme.typography.bodySmall)
                for ((index, shop) in stores.withIndex()) {
                    if (index == 2) {
                        TextButton(onClick = { all = !all }) {
                            Text(stringResource(if (all) R.string.common_show_less else R.string.book_stores_all))
                        }
                        if (!all) break
                    }
                    OutlinedCard(
                        onClick = {
                            // Resolve a single search URL only after the reader chooses a store.
                            failed = try {
                                browser.openUri(shop.searchUrl(storeQuery(item), country))
                                onOpened(emptyList())
                                null
                            } catch (_: ActivityNotFoundException) { shop }
                            catch (_: IllegalArgumentException) { shop }
                            catch (_: SecurityException) { shop }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(shop.label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(shop.hint()), style = MaterialTheme.typography.bodySmall)
                            if (shop.manualSearch) Text(stringResource(R.string.book_stores_manual),
                                style = MaterialTheme.typography.bodySmall)
                            if (failed == shop) {
                                Text(stringResource(R.string.book_stores_browser), color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            }
                        }
                    }
                    if (shop == BookStore.EBOOKS) EbooksLookup(item, country, onOpened)
                    if (shop.manualSearch && clipboard != null) {
                        TextButton(onClick = {
                            clipboard.setPrimaryClip(ClipData.newPlainText(shop.label, storeQuery(item)))
                            copied = true
                        }) {
                            Text(stringResource(if (copied) R.string.book_stores_copied else R.string.book_stores_copy))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onImport() }) { Text(stringResource(R.string.common_import_epub)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_back)) } },
    )
}
