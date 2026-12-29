package io.theficos.ereader.ui.reader

import java.security.MessageDigest
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication

/** Stable identity, independent of credential rotation. No raw account information is stored. */
fun memoryAccountKey(origin: String, subject: String): String = MessageDigest.getInstance("SHA-256")
    .digest((origin.trimEnd('/') + "\u0000" + subject).toByteArray())
    .joinToString("") { "%02x".format(it) }

enum class StopBoundary { SECTION, RESOURCE, END }
data class StoppingPoint(val locations: Int, val boundary: StopBoundary, val fractionOfBook: Double)

/** Distances use publication locations, never screen pages or elapsed wall-clock time. */
fun stoppingPoint(publication: Publication, current: Locator?, positions: List<Locator>?): StoppingPoint? =
    estimateStoppingPoint(publication.readingOrder.map { it.href.toString() },
        publication.tableOfContents, current, positions.orEmpty())

internal fun estimateStoppingPoint(
    readingOrder: List<String>, toc: List<Link>, current: Locator?, positions: List<Locator>,
): StoppingPoint? {
    current ?: return null
    if (positions.isEmpty() || readingOrder.isEmpty()) return null
    fun resource(href: String) = href.substringBefore('#')
    val currentResource = resource(current.href.toString())
    val spineIndex = readingOrder.indexOfFirst { resource(it) == currentResource }
    if (spineIndex < 0) return null
    val nextResource = readingOrder.getOrNull(spineIndex + 1)?.let(::resource)
    // A global position number is the only unambiguous index; don't guess from resource progress.
    val position = current.locations.position ?: return null
    val currentIndex = positions.indexOfFirst { it.locations.position == position }
    if (currentIndex < 0 || resource(positions[currentIndex].href.toString()) != currentResource) return null
    val numbered = positions.mapNotNull { it.locations.position }
    if (numbered.size != positions.size || numbered.first() < 1 ||
        numbered.zipWithNext().any { (a, b) -> b <= a }) return null
    // Contents entries and positions both run into the thousands: read each address once.
    val resources = positions.map { resource(it.href.toString()) }
    val firstOfFragment = buildMap {
        positions.forEachIndexed { index, at ->
            if (resources[index] != currentResource) return@forEachIndexed
            for (id in at.locations.fragments + at.href.toString().substringAfter('#', "")) putIfAbsent(id, index)
        }
    }
    val firstOfCurrent = resources.indexOf(currentResource)
    val firstOfNext = if (nextResource == null) -1 else resources.indexOf(nextResource)
    val boundaries = mutableListOf<Pair<Int, StopBoundary>>()
    fun visit(links: List<Link>) {
        links.forEach { link ->
            val href = link.href.toString()
            val fragment = href.substringAfter('#', "")
            // Fragment-bearing TOC entries only count when a position actually resolves them.
            val index = when (resource(href)) {
                currentResource -> if (fragment.isEmpty()) firstOfCurrent else firstOfFragment[fragment] ?: -1
                nextResource -> if (fragment.isEmpty()) firstOfNext else -1
                else -> -1
            }
            if (index > currentIndex) {
                boundaries += index to if (fragment.isNotEmpty()) StopBoundary.SECTION else StopBoundary.RESOURCE
            }
            visit(link.children)
        }
    }
    visit(toc)
    if (firstOfNext > currentIndex) boundaries += firstOfNext to StopBoundary.RESOURCE
    fun result(index: Int, boundary: StopBoundary): StoppingPoint {
        val distance = (index - currentIndex).coerceAtLeast(0)
        return StoppingPoint(distance, boundary, distance.toDouble() / positions.size)
    }
    val next = boundaries.minByOrNull { it.first }
    if (next != null) return result(next.first, next.second)
    // End is defensible only in the final resource with a final reading-order position.
    if (spineIndex != readingOrder.lastIndex || resource(positions.last().href.toString()) != currentResource) return null
    return result(if (current.locations.totalProgression == 1.0) currentIndex else positions.size, StopBoundary.END)
}
