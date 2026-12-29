package io.theficos.ereader.sideload

import androidx.annotation.StringRes
import io.theficos.quire.R

private val licenseTypes = setOf(
    "application/vnd.adobe.adept+xml",
    "application/vnd.readium.lcp.license.v1.0+json",
)
private val kindleTypes = setOf(
    "application/vnd.amazon.ebook",
    "application/x-mobipocket-ebook",
    "application/x-mobi8-ebook",
    "application/x-kindle-application",
)

// Store downloads can be licenses or Kindle files. Let readers pick these from the
// queue so they get an explanation instead of a mysteriously disabled file.
internal fun queueImportTypes() = arrayOf("application/epub+zip", "application/zip", "application/octet-stream") +
    licenseTypes + kindleTypes

internal fun unsupportedBookFormat(name: String?, mime: String?): SideloadFailure? {
    val type = mime?.substringBefore(';')?.trim()?.lowercase()
    val extension = name?.trim()?.substringAfterLast('.', "")?.lowercase()
    return when {
        type in licenseTypes || extension == "acsm" || extension == "lcpl" -> SideloadFailure.LicenseFile
        type in kindleTypes || extension in setOf("azw", "azw3", "azw4", "kfx", "mobi") ->
            SideloadFailure.KindleFormat
        else -> null
    }
}

@get:StringRes
internal val SideloadFailure.messageRes: Int
    get() = when (this) {
        SideloadFailure.ProtectedEpub -> R.string.import_protected_epub
        SideloadFailure.LicenseFile -> R.string.import_license_file
        SideloadFailure.KindleFormat -> R.string.import_kindle_format
        SideloadFailure.InvalidEpub -> R.string.common_not_a_valid_epub
        SideloadFailure.UriUnreadable -> R.string.common_couldn_t_read_the_file
        SideloadFailure.NoSpace -> R.string.import_no_space
        SideloadFailure.IoError -> R.string.sideload_import_failed_try_again
    }

@get:StringRes
internal val SideloadResult.AlreadyImported.messageRes: Int
    get() = if (restored) R.string.sideload_file_restored else R.string.sideload_already_in_your_library
