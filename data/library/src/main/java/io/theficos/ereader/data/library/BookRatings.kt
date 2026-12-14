package io.theficos.ereader.data.library

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class BookRating(
    @SerialName("book_key") val bookKey: String,
    val stars: Int?,
    @SerialName("updated_at") val updatedAt: Long,
) {
    init {
        require(bookKey.isNotBlank() && bookKey.length <= 256)
        require(stars == null || stars in 1..5)
        require(updatedAt >= 0)
    }
}

@Serializable
internal data class BookRatings(val ratings: List<BookRating>)

fun interface BookRatingSync {
    suspend fun syncRatings(changes: List<BookRating>): List<BookRating>
}
