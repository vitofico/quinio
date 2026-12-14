package io.theficos.ereader.core.metadata

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubProtectionTest {
    @get:Rule val tmp = TemporaryFolder()

    private val container = """
        <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles><rootfile full-path="Book/content.opf"/></rootfiles>
        </container>
    """.trimIndent()
    private val defaultEntries = mapOf(
        "META-INF/container.xml" to container,
        "Book/content.opf" to """<package xmlns="http://www.idpf.org/2007/opf"/>""",
        "Book/One Font.otf" to "font",
        "Book/two.ttf" to "font",
        "Book/chapter.xhtml" to "chapter",
    )

    private fun book(entries: Map<String, String> = defaultEntries): File {
        val file = tmp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private fun withEncryption(xml: String) = classifyEpubProtection(
        book(defaultEntries + ("META-INF/encryption.xml" to xml)),
    )

    private fun encryption(records: String) = """
        <encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container"
            xmlns:e="http://www.w3.org/2001/04/xmlenc#">$records</encryption>
    """.trimIndent()

    private fun encrypted(method: String, uri: String) = """
        <e:EncryptedData>
          <e:EncryptionMethod Algorithm="$method"/>
          <e:CipherData><e:CipherReference URI="$uri"/></e:CipherData>
        </e:EncryptedData>
    """.trimIndent()

    private val idpf = encrypted("http://www.idpf.org/2008/embedding", "Book/One%20Font.otf")
    private val adobe = encrypted("http://ns.adobe.com/pdf/enc#RC", "Book/two.ttf")
    private val content = encrypted("http://www.w3.org/2001/04/xmlenc#aes128-cbc", "Book/chapter.xhtml")

    @Test fun ordinaryBookAndFontObfuscationDoNotSignalContentProtection() {
        assertThat(classifyEpubProtection(book())).isEqualTo(EpubProtection.NO_MARKERS)
        assertThat(withEncryption(encryption(idpf + adobe))).isEqualTo(EpubProtection.NO_MARKERS)
    }

    @Test fun unknownFontExtensionsUseResolvedOpfManifestMediaTypes() {
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf"><manifest>
                <item id="a" href="../Fonts/One%20Font" media-type="font/otf"/>
                <item id="b" href="fonts/two.bin" media-type="application/vnd.ms-opentype"/>
            </manifest></package>
        """.trimIndent()
        val records = idpf.replace("Book/One%20Font.otf", "Fonts/One%20Font") +
            adobe.replace("Book/two.ttf", "Book/fonts/two.bin")
        fun classify(manifest: String) = classifyEpubProtection(book(defaultEntries + mapOf(
            "Book/content.opf" to manifest,
            "Fonts/One Font" to "font",
            "Book/fonts/two.bin" to "font",
            "META-INF/encryption.xml" to encryption(records),
        )))
        assertThat(classify(opf)).isEqualTo(EpubProtection.NO_MARKERS)
        assertThat(classify(opf.replace("font/otf", "application/xhtml+xml"))).isEqualTo(EpubProtection.PROTECTED)
        assertThat(classify(opf.replace("two.bin", "other.bin"))).isEqualTo(EpubProtection.PROTECTED)
        assertThat(classify(" ".repeat(530_000) + opf)).isEqualTo(EpubProtection.UNREADABLE)
    }

    @Test fun encryptedContentIsDetectedAlongsideObfuscatedFonts() {
        assertThat(withEncryption(encryption(idpf + content + adobe))).isEqualTo(EpubProtection.PROTECTED)
        assertThat(withEncryption(encryption(content.replace("chapter.xhtml", "two.ttf"))))
            .isEqualTo(EpubProtection.PROTECTED)
        assertThat(withEncryption(encryption(adobe.replace("two.ttf", "chapter.xhtml"))))
            .isEqualTo(EpubProtection.PROTECTED)
    }

    @Test fun lcpAndAdobeRightsAreDetectedEvenWithObfuscatedFonts() {
        val rights = """<adept:rights xmlns:adept="http://ns.adobe.com/adept"><adept:licenseToken/></adept:rights>"""
        for (marker in listOf("META-INF/rights.xml" to rights, "META-INF/license.lcpl" to "{}")) {
            val file = book(defaultEntries + marker + ("META-INF/encryption.xml" to encryption(idpf)))
            assertThat(classifyEpubProtection(file)).isEqualTo(EpubProtection.PROTECTED)
        }
    }

    @Test fun copyrightDeclarationsDoNotSignalProtectionAndBomIsAccepted() {
        val file = book(defaultEntries + mapOf(
            "META-INF/container.xml" to "\uFEFF$container",
            "META-INF/rights.xml" to """<rights xmlns="urn:copyright">All rights reserved.</rights>""",
            "META-INF/encryption.xml" to "\uFEFF${encryption(idpf)}",
        ))
        assertThat(classifyEpubProtection(file)).isEqualTo(EpubProtection.NO_MARKERS)
        assertThat(withEncryption("\uFEFF${encryption(content)}")).isEqualTo(EpubProtection.PROTECTED)
    }

    @Test fun missingOrBrokenContainersAreInconclusive() {
        for (file in listOf(
            File(tmp.root, "absent.epub"), tmp.newFile(), book(mapOf("META-INF/rights.xml" to "text")),
            book(defaultEntries - "Book/content.opf"),
            book(defaultEntries + ("META-INF/container.xml" to " ".repeat(530_000) + container)),
        )) assertThat(classifyEpubProtection(file)).isEqualTo(EpubProtection.UNREADABLE)
    }

    @Test fun malformedOversizedAndUnsupportedProtectionMetadataAreInconclusive() {
        for (xml in listOf(
            "<encryption>", encryption(""), encryption("<e:EncryptedData/>"),
            encryption(idpf.replace("Book/One%20Font.otf", "")),
            encryption("<e:EncryptedData/>" + idpf),
            encryption(" ".repeat(530_000) + idpf),
            encryption("<n>".repeat(80) + "</n>".repeat(80)),
            """<!DOCTYPE encryption SYSTEM "file:///missing">""" + encryption(idpf),
        )) assertThat(withEncryption(xml)).isEqualTo(EpubProtection.UNREADABLE)
    }
}
