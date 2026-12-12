package io.theficos.ereader.core.model

const val MAX_HIGHLIGHT_COMMENT_LENGTH = 16_384

/** Stable semantic colours; reader themes choose the actual drawing tint. */
enum class HighlightColour { YELLOW, GREEN, PINK }

/** A local annotation belongs to a library identity, independently of a downloaded file. */
data class Highlight(
    val id: String,
    val identity: DocumentIdentity,
    val locator: String,
    val text: String,
    val colour: HighlightColour,
    val bookTitle: String,
    val bookAuthor: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val comment: String? = null,
) {
    val exceedsSyncLimits: Boolean get() =
        locator.tooLong(262_144) || text.tooLong(262_144) ||
            bookTitle.tooLong(16_384) || bookAuthor?.tooLong(16_384) == true ||
            comment?.tooLong(MAX_HIGHLIGHT_COMMENT_LENGTH) == true ||
            identity.contentHash?.tooLong(1024) == true

    private fun String.tooLong(limit: Int) = length > limit && codePointCount(0, length) > limit
}
