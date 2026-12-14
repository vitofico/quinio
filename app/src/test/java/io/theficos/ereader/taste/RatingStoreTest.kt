package io.theficos.ereader.taste

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.theficos.ereader.auth.AccountCredentials
import io.theficos.ereader.data.library.BookRating
import io.theficos.ereader.data.library.BookRatingSync
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class RatingStoreTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val prefs get() = context.getSharedPreferences("book_ratings", Context.MODE_PRIVATE)
    private val alice = AccountCredentials.Basic("https://example.org/", "alice", "pw")
    private val bob = alice.copy(username = "bob")
    private val account = MutableStateFlow<AccountCredentials?>(alice)
    private val calls = mutableListOf<List<BookRating>>()

    @Before fun reset() { prefs.edit().clear().commit() }

    private fun TestScope.store(
        respond: suspend (List<BookRating>) -> List<BookRating> = { it },
    ) = RatingStore(
        context, account, { it.subject },
        { user -> BookRatingSync { batch ->
            assertThat(user).isEqualTo(account.value)
            calls.add(batch)
            respond(batch)
        } },
        backgroundScope, clock = { 100L },
    )

    @Test fun deviceOnlyRatingsWaitForAdmissionAndIgnoreRemoteEdits() = runTest {
        var excluded = setOf("private")
        val store = RatingStore(context, account, { it.subject }, {
            BookRatingSync { batch ->
                calls.add(batch)
                if (excluded.isEmpty()) batch else listOf(BookRating("private", 1, 200))
            }
        }, backgroundScope, clock = { 100L }, deviceOnly = { excluded })
        store.rate("private", 5)
        store.rate("document:7", 2)
        store.setSyncEnabled(true)
        runCurrent()
        assertThat(calls.single()).isEmpty()
        assertThat(store.ratings.value["private"]).isEqualTo(5)
        excluded = emptySet()
        store.refresh()
        runCurrent()
        assertThat(calls.last()).containsExactly(BookRating("private", 5, 100))
    }

    @Test fun oldVotesAreNeverOfferedToAnotherProfileEvenBeforeCollectorsResume() = runTest {
        val store = store()
        store.rate("alice-book", 5)
        assertThat(store.forOwner(alice.subject).first()).containsEntry("alice-book", 5)
        account.value = bob
        assertThat(store.forOwner(bob.subject).first()).isEmpty()
        assertThat(store.forOwner(alice.subject).first()).isEmpty()
        runCurrent()
        store.rate("bob-book", 4)
        assertThat(store.forOwner(bob.subject).first()).containsExactly("bob-book", 4)
    }

    @Test fun guestAndServerRatingsNeverMixAndSyncRequiresSeparateConsent() = runTest {
        account.value = null
        val ratings = store()
        ratings.rate("book", 1)
        ratings.setPromptsEnabled(false)
        ratings.setSyncEnabled(true)
        runCurrent()
        assertThat(ratings.syncStatus.value).isEqualTo(RatingSyncStatus.UNAVAILABLE)
        account.value = alice
        runCurrent()
        assertThat(ratings.promptsEnabled.value).isTrue()
        assertThat(ratings.ratings.value).isEmpty()
        ratings.rate("book", 5)
        runCurrent()
        assertThat(calls).isEmpty()
        ratings.setSyncEnabled(true)
        runCurrent()
        assertThat(calls.single()).containsExactly(BookRating("book", 5, 100))
        account.value = bob
        runCurrent()
        assertThat(ratings.ratings.value).isEmpty()
        assertThat(ratings.syncEnabled.value).isFalse()
        account.value = null
        runCurrent()
        assertThat(ratings.ratings.value).containsExactly("book", 1)
        assertThat(ratings.promptsEnabled.value).isFalse()
    }

    @Test fun failedOfflineEditsSurviveRestartAndOnlyPendingVersionsAreUploaded() = runTest {
        val first = store { throw IOException() }
        first.rate("book", 3)
        first.setSyncEnabled(true)
        runCurrent()
        assertThat(first.syncStatus.value).isEqualTo(RatingSyncStatus.FAILED)
        assertThat(first.ratings.value).containsExactly("book", 3)
        val restarted = store()
        runCurrent()
        assertThat(calls.last()).containsExactly(BookRating("book", 3, 100))
        assertThat(restarted.syncStatus.value).isEqualTo(RatingSyncStatus.SYNCED)
        restarted.rate("book", null)
        runCurrent()
        assertThat(calls.last()).containsExactly(BookRating("book", null, 101))
        restarted.refresh()
        runCurrent()
        assertThat(calls.last()).isEmpty()
        assertThat(restarted.ratings.value).isEmpty()
    }

    @Test fun conflictsUseLatestThenDeletionThenLargerRating() = runTest {
        val ratings = store { changes ->
            changes + listOf(
                BookRating("deleted", null, 100), BookRating("higher", 4, 100),
                BookRating("newer", 1, 200), BookRating("older", 5, 99),
            )
        }
        listOf("deleted", "higher", "newer", "older").forEach { ratings.rate(it, 3) }
        ratings.setSyncEnabled(true)
        runCurrent()
        assertThat(ratings.ratings.value).containsExactly("higher", 4, "newer", 1, "older", 3)
    }

    @Test fun staleResponsesCannotWriteAfterSignOutOrOptOut() = runTest {
        val blocked = CompletableDeferred<List<BookRating>>()
        val ratings = store { blocked.await() }
        ratings.setSyncEnabled(true)
        runCurrent()
        ratings.setSyncEnabled(false)
        account.value = bob
        runCurrent()
        blocked.complete(listOf(BookRating("private", 4, 1)))
        runCurrent()
        assertThat(ratings.ratings.value).isEmpty()
        account.value = alice
        runCurrent()
        assertThat(ratings.syncEnabled.value).isFalse()
        assertThat(ratings.ratings.value).isEmpty()
    }

    @Test fun aLaterChangeIsNotAcknowledgedByAnEarlierRequest() = runTest {
        val release = CompletableDeferred<Unit>()
        val ratings = store { changes -> release.await(); changes }
        ratings.rate("book", 3)
        ratings.setSyncEnabled(true)
        runCurrent()
        ratings.rate("book", 5)
        release.complete(Unit)
        runCurrent()
        assertThat(calls.map { it.single().stars }).containsExactly(3, 5).inOrder()
        assertThat(ratings.ratings.value).containsExactly("book", 5)
    }

    @Test fun malformedLocalCopyCanBeReplacedAndOnlyValidEditsEnterBatches() = runTest {
        prefs.edit().putString("account:alice", "broken").commit()
        val ratings = store()
        ratings.rate(" ", 4)
        ratings.rate("x".repeat(257), 3)
        ratings.rate("invalid", 0)
        ratings.rate("invalid", 6)
        repeat(101) { ratings.rate("book$it", 2) }
        ratings.setSyncEnabled(true)
        runCurrent()
        assertThat(calls.map { it.size }).containsExactly(100, 1).inOrder()
        assertThat(ratings.ratings.value).hasSize(101)
    }
}
