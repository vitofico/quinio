package io.theficos.ereader.core.metadata

import java.io.File
import java.util.zip.ZipFile
import org.w3c.dom.Element

enum class OfflineChapter { READY, MISSING, POSITION, DAMAGED, PARTIAL }

/** Check one resource inside a closed local EPUB without opening a navigator or following remote links. */
fun checkOfflineChapter(file: File, href: String?): OfflineChapter {
    if (!file.isFile) return OfflineChapter.MISSING
    return try {
        ZipFile(file).use { zip ->
            val epub = LocalSpine(zip)
            val index = if (href == null) 0 else epub.index(href) ?: return OfflineChapter.POSITION
            val target = epub.key(index)
            require((zip.getEntry(target)?.size ?: 0L) > 0L)
            if (epub.isImage(index)) return OfflineChapter.READY
            val page = epub.xml(target)
            require(page.getElementsByTagNameNS("*", "body").length > 0)
            fun asset(parent: String, raw: String) = OpfCoverLocator.resolve(parent, raw)
                ?.let(zip::getEntry)?.takeIf { it.size > 0 }
            val nodes = page.getElementsByTagName("*")
            for (i in 0 until nodes.length) {
                val node = nodes.item(i) as Element
                val ref = when (node.localName) {
                    "img" -> node.getAttribute("src")
                    "image" -> node.getAttribute("href").ifEmpty { node.getAttribute("xlink:href") }
                    "link" -> if (node.getAttribute("rel") == "stylesheet") node.getAttribute("href") else continue
                    else -> continue
                }
                if (ref.startsWith("data:")) continue
                val entry = asset(target, ref) ?: return OfflineChapter.PARTIAL
                if (node.localName == "link") {
                    if (entry.size > 2_097_152) return OfflineChapter.PARTIAL
                    val css = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                    if (fontRef.findAll(css).any { asset(entry.name, it.groupValues[1]) == null }) return OfflineChapter.PARTIAL
                }
            }
            OfflineChapter.READY
        }
    } catch (_: Exception) { OfflineChapter.DAMAGED }
}

private val fontRef = Regex("""url\(\s*['"]?([^'")]+?\.(?:ttf|otf|woff2?))['"]?\s*\)""", RegexOption.IGNORE_CASE)


/** Use a single local spine for all comparisons, including a possible second reference to a file. */
class LocalSpine(private val zip: ZipFile) {
    private val parser = newSafeDocumentBuilder()
    internal fun xml(key: String) = zip.getInputStream(requireNotNull(zip.getEntry(key)).also {
        require(it.size in 1..8_388_608L)
    }).use { parser.parse(it) }
    private val container = xml("META-INF/container.xml")
    private val path = (container.getElementsByTagNameNS("*", "rootfile").item(0) as Element).getAttribute("full-path")
    private val manifest = xml(path)
    private fun entries(name: String) = manifest.getElementsByTagNameNS("*", name).let { nodes ->
        List(nodes.length) { nodes.item(it) as Element }
    }
    private val byId = entries("item").associateBy { it.getAttribute("id") }
    private val spine = entries("itemref").mapNotNull { byId[it.getAttribute("idref")] }
    init { require(spine.isNotEmpty()) }
    private fun location(item: Element) = OpfCoverLocator.resolve(path, item.getAttribute("href"))

    internal fun key(index: Int): String = requireNotNull(location(spine[index]))

    internal fun isImage(index: Int) = spine[index].getAttribute("media-type").startsWith("image/")

    fun index(href: String): Int? {
        val key = OpfCoverLocator.resolve("", href) ?: return null
        return spine.indices.singleOrNull { location(spine[it]) == key }
    }

    fun bodyText(index: Int): String? =
        xml(key(index)).getElementsByTagNameNS("*", "body").item(0)?.textContent
}
