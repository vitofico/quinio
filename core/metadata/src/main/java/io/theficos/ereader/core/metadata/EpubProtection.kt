package io.theficos.ereader.core.metadata

import java.io.DataInputStream
import java.io.File
import java.io.StringReader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** NO_MARKERS is an observation about this container, never a guarantee of unrestricted use. */
enum class EpubProtection { NO_MARKERS, PROTECTED, UNREADABLE }

private const val OCF = "urn:oasis:names:tc:opendocument:xmlns:container"
private const val XML_ENCRYPTION = "http://www.w3.org/2001/04/xmlenc#"
private val fontMethods = setOf("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC")
private val fontExtensions = setOf("ttf", "otf", "woff", "woff2", "ttc", "otc", "eot")

private val legacyFontTypes = setOf(
    "application/vnd.ms-opentype", "application/font-sfnt", "application/font-woff",
    "application/x-font-ttf", "application/x-font-opentype", "application/x-font-otf",
    "application/x-font-truetype", "application/vnd.ms-fontobject",
)

/** Read only local OCF metadata. Never open a license, follow a reference or decode protected content. */
fun classifyEpubProtection(file: File): EpubProtection = try {
    ZipFile(file).use { zip ->
        var path: String? = null
        zip.scan(requireNotNull(zip.getEntry("META-INF/container.xml"))) { depth, ns, name, attributes ->
            if (depth == 1) require(name == "container" && ns == OCF)
            if (name == "rootfile" && ns == OCF && path == null) path = attributes.getValue("", "full-path")
        }
        val opf = requireNotNull(zip.getEntry(requireNotNull(path)))
        require(!opf.isDirectory && opf.size > 0)

        zip.getEntry("META-INF/license.lcpl")?.let { license ->
            require(!license.isDirectory && license.size > 0)
            return@use EpubProtection.PROTECTED
        }
        // OCF also permits plain copyright declarations here. Only recognize ADEPT elements.
        zip.getEntry("META-INF/rights.xml")?.let { rights ->
            var adept = false
            zip.scan(rights) { _, ns, name, _ ->
                if (ns == "http://ns.adobe.com/adept" &&
                    name in setOf("rights", "licenseToken", "encryptedKey")) adept = true
            }
            if (adept) return@use EpubProtection.PROTECTED
        }
        val encryption = zip.getEntry("META-INF/encryption.xml") ?: return@use EpubProtection.NO_MARKERS
        val unknownTargets = mutableSetOf<String>()
        var records = 0
        var methods = 0
        var references = 0
        var protectionFound = false
        var incomplete = false
        zip.scan(encryption) { depth, ns, name, attributes ->
            if (depth == 1) require(name == "encryption" && (ns == OCF || ns.isEmpty()))
            if (protectionFound) return@scan
            if (ns != XML_ENCRYPTION && ns != OCF && ns.isNotEmpty()) {
                if (depth == 2) incomplete = true
                return@scan
            }
            when (name) {
                "EncryptedKey" -> protectionFound = true
                "EncryptedData" -> {
                    require(depth == 2)
                    if (records != methods || records != references) incomplete = true
                    records++
                }
                "EncryptionMethod" -> {
                    require(depth == 3 && methods < records)
                    methods++
                    val algorithm = attributes.getValue("", "Algorithm").orEmpty().trim()
                    if (algorithm.isEmpty()) incomplete = true
                    else if (algorithm !in fontMethods) protectionFound = true
                }
                "CipherReference" -> {
                    require(depth == 4 && references < records)
                    references++
                    val target = OpfCoverLocator.resolve("", attributes.getValue("", "URI").orEmpty())
                    if (target == null) incomplete = true
                    else if (target.substringAfterLast('.', "").lowercase() !in fontExtensions) unknownTargets.add(target)
                }
            }
        }
        when {
            protectionFound -> EpubProtection.PROTECTED
            incomplete || records == 0 || records != methods || records != references -> EpubProtection.UNREADABLE
            unknownTargets.isNotEmpty() && !zip.declaresFonts(opf, unknownTargets) -> EpubProtection.PROTECTED
            else -> EpubProtection.NO_MARKERS
        }
    }
} catch (_: Exception) {
    EpubProtection.UNREADABLE
}

/** Manifest links are relative to the OPF. Cipher references are relative to the container root. */
private fun ZipFile.declaresFonts(opf: ZipEntry, targets: Set<String>): Boolean {
    val remaining = targets.toMutableSet()
    var manifest = false
    scan(opf) { depth, ns, name, attributes ->
        val packageElement = ns == "http://www.idpf.org/2007/opf" || ns.isEmpty()
        if (depth == 1) require(packageElement && name == "package")
        if (depth == 2) manifest = packageElement && name == "manifest"
        if (!manifest || !packageElement || depth != 3 || name != "item") return@scan
        val type = attributes.getValue("", "media-type").orEmpty().substringBefore(';').trim().lowercase()
        if (type.startsWith("font/") || type in legacyFontTypes) {
            val href = attributes.getValue("", "href").orEmpty()
            OpfCoverLocator.resolve(opf.name, href)?.let { remaining.remove(it) }
        }
    }
    return remaining.isEmpty()
}

/** Check the inflated length as well as the ZIP header. Parse only the already bounded text. */
private fun ZipFile.scan(entry: ZipEntry, onElement: (Int, String, String, Attributes) -> Unit) {
    require(entry.size in 1..524_288L)
    val bytes = ByteArray(entry.size.toInt())
    DataInputStream(getInputStream(entry)).use {
        it.readFully(bytes)
        require(it.read() == -1)
    }
    val bom = if (bytes.size < 2) 0 else (bytes[0].toInt() and 255) * 256 + (bytes[1].toInt() and 255)
    val charset = if (bom == 0xfeff || bom == 0xfffe) Charsets.UTF_16 else Charsets.UTF_8
    val xml = charset.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    require("<!DOCTYPE" !in xml && '\u0000' !in xml)
    val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
    parser.parse(InputSource(StringReader(xml)), object : DefaultHandler() {
        var depth = 0
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("External references are unsupported")
        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            require(++depth <= 64)
            onElement(depth, uri, localName, attributes)
        }
        override fun endElement(uri: String, localName: String, qName: String) {
            depth--
        }
    })
}
