package io.theficos.ereader.data.library

import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.testing.awaitRequest
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test

class BookRatingClientTest {
    @Test fun explicitNullTombstoneAndEmptyPullUseTheSameEndpoint() = runTest {
        MockWebServer().use { server ->
            server.start()
            val client = LibraryClient({ server.url("/").toString() }, OkHttpClient())
            val rows = listOf(BookRating("abc", null, 123), BookRating("def", 4, 321))
            val json = """{"ratings":[{"book_key":"abc","stars":null,"updated_at":123},{"book_key":"def","stars":4,"updated_at":321}]}"""
            repeat(2) { server.enqueue(MockResponse().setBody(json)) }
            assertThat(client.syncRatings(rows)).isEqualTo(rows)
            val sent = server.awaitRequest()
            assertThat(sent.method).isEqualTo("POST")
            assertThat(sent.path).isEqualTo("/library/v1/book-ratings")
            assertThat(sent.body.readUtf8()).isEqualTo(json)
            assertThat(client.syncRatings(emptyList())).isEqualTo(rows)
            assertThat(server.awaitRequest().body.readUtf8()).isEqualTo("""{"ratings":[]}""")
            assertThat(runCatching { client.syncRatings(List(101) { rows.first() }) }.exceptionOrNull())
                .isInstanceOf(IllegalArgumentException::class.java)
            assertThat(server.requestCount).isEqualTo(2)
        }
    }
}
