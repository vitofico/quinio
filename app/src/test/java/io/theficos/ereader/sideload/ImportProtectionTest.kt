package io.theficos.ereader.sideload

import com.google.common.truth.Truth.assertThat
import io.theficos.quire.R
import org.junit.Test

class ImportProtectionTest {
    @Test fun queuePickerExplainsKnownLicenseAndKindleTypesEvenWithoutAFileName() {
        val types = queueImportTypes().toList()
        assertThat(types).contains("application/octet-stream")
        assertThat(unsupportedBookFormat("book.acsm", "application/octet-stream")).isEqualTo(SideloadFailure.LicenseFile)
        assertThat(types).containsAtLeast("application/epub+zip", "application/zip", "application/vnd.adobe.adept+xml",
            "application/vnd.readium.lcp.license.v1.0+json", "application/vnd.amazon.ebook", "application/x-mobipocket-ebook")
        assertThat(unsupportedBookFormat(null, "APPLICATION/VND.ADOBE.ADEPT+XML; charset=utf-8"))
            .isEqualTo(SideloadFailure.LicenseFile)
        assertThat(unsupportedBookFormat("001", "application/vnd.readium.lcp.license.v1.0+json"))
            .isEqualTo(SideloadFailure.LicenseFile)
        assertThat(unsupportedBookFormat(null, "application/vnd.amazon.ebook")).isEqualTo(SideloadFailure.KindleFormat)
        assertThat(unsupportedBookFormat("my.azw3.epub", "application/zip")).isNull()
        assertThat(unsupportedBookFormat(null, null)).isNull()
        assertThat(SideloadFailure.LicenseFile.messageRes).isEqualTo(R.string.import_license_file)
        assertThat(SideloadFailure.KindleFormat.messageRes).isEqualTo(R.string.import_kindle_format)
        assertThat(SideloadFailure.ProtectedEpub.messageRes).isEqualTo(R.string.import_protected_epub)
    }
}
