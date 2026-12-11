package io.theficos.ereader.ui.reader

/** Independent transitions compose: finishing one recovery cannot release another one's guard. */
internal class ReadingPositionGate {
    enum class Hold { LAYOUT, HIGHLIGHT, EXPLORATION }
    private val holds = mutableSetOf<Hold>()
    val mayPublish: Boolean get() = holds.isEmpty()
    fun held(reason: Hold): Boolean = reason in holds
    fun hold(reason: Hold) { holds += reason }
    fun release(reason: Hold) { holds -= reason }
    fun set(reason: Hold, held: Boolean) { if (held) hold(reason) else release(reason) }
}
