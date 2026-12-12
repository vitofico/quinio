package io.theficos.ereader.domain.restore

import io.theficos.ereader.core.model.DocumentIdentity
import io.theficos.ereader.data.library.LibraryItemResponse
import io.theficos.ereader.data.sync.ProgressItemDto
import io.theficos.ereader.data.library.LibraryHttpException
import kotlinx.coroutines.CancellationException

/** Live progress of a restore run: [done] of [total] candidate books processed. */
data class RestoreProgress(val done: Int, val total: Int)

/** Outcome counters for one restore run, rendered as a snackbar summary. */
data class RestoreSummary(
    val requested: Int,
    val downloaded: Int,
    val skippedExisting: Int,
    val skippedUnfetchable: Int,
    val failed: Int,
    val editionMismatch: Int = 0,
    val progressFailed: Boolean = false,
    val signInRequired: Boolean = false,
)

internal class EditionChanged : Exception()
internal class EditionAlreadyPresent : Exception()
internal class RestoreLoginRequired : Exception()

/** One book selected for restore: an in-progress position joined to its mirror row. */
data class RestoreCandidate(
    val progress: ProgressItemDto,
    val opdsHref: String,
    val title: String,
    val authors: List<String>,
    val catalogId: String? = null,
) {
    val identity: DocumentIdentity
        get() = DocumentIdentity(
            metadataId = progress.document.metadataId,
            contentHash = progress.document.contentHash,
            identityHashVersion = progress.document.identityHashVersion,
        )
}

/**
 * Best-effort restore of in-progress books after a fresh install / data wipe.
 *
 * Collaborators are injected as suspend lambdas so the join/filter logic is
 * unit-testable without OkHttp/Room. Real wiring lives in [AppContainer].
 *
 * Flow: pull mirror -> pull progress -> keep in-progress (not finished, not
 * abandoned, percent > [minPercentExclusive]) -> join on content_hash for the
 * download href -> per book: skip if unfetchable or already present, else
 * download+insert -> finally apply the pulled positions so restored books open
 * where the user left off.
 */
class RestoreInProgressUseCase(
    private val fetchLibraryItems: suspend () -> List<LibraryItemResponse>,
    private val fetchInProgress: suspend () -> List<ProgressItemDto>,
    private val isPresent: suspend (DocumentIdentity) -> Boolean,
    private val downloadAndInsert: suspend (RestoreCandidate) -> Unit,
    private val applyPositions: suspend (List<ProgressItemDto>) -> Unit,
    private val minPercentExclusive: Double = 0.0,
) {
    suspend fun run(onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): RestoreSummary {
        val mirrorByHash: Map<String, LibraryItemResponse>
        val inProgress: List<ProgressItemDto>
        try {
            mirrorByHash = fetchLibraryItems().associateBy { it.contentHash }
            inProgress = fetchInProgress().filter {
                it.finishedAt == null && it.abandonedAt == null && it.percent > minPercentExclusive
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val login = error is RestoreLoginRequired || (error is LibraryHttpException && error.code == 401)
            return RestoreSummary(0, 0, 0, 0, 0, progressFailed = true, signInRequired = login)
        }
        val candidates = inProgress.mapNotNull { p ->
            val item = mirrorByHash[p.document.contentHash] ?: return@mapNotNull null
            val href = item.opdsHref ?: return@mapNotNull null
            RestoreCandidate(progress = p, opdsHref = href, title = item.title, authors = item.authors, catalogId = item.catalogId)
        }

        onProgress(0, candidates.size)

        var downloaded = 0
        var skippedExisting = 0
        var skippedUnfetchable = 0
        var failed = 0
        val mismatches = mutableSetOf<String>()
        candidates.forEachIndexed { index, c ->
            try {
                when {
                    !isHttp(c.opdsHref) -> skippedUnfetchable++
                    mirrorByHash[c.progress.document.contentHash]?.identityHashVersion != c.identity.identityHashVersion ->
                        throw EditionChanged()
                    isPresent(c.identity) -> skippedExisting++
                    else -> {
                        downloadAndInsert(c)
                        downloaded++
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: EditionAlreadyPresent) {
                skippedExisting++
            } catch (_: EditionChanged) {
                mismatches += c.progress.document.contentHash
            } catch (_: Exception) {
                failed++
            }
            onProgress(index + 1, candidates.size)
        }

        val progressFailed = try {
            applyPositions(inProgress.filterNot { it.document.contentHash in mismatches })
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }

        return RestoreSummary(
            requested = candidates.size,
            downloaded = downloaded,
            skippedExisting = skippedExisting,
            skippedUnfetchable = skippedUnfetchable,
            failed = failed,
            editionMismatch = mismatches.size,
            progressFailed = progressFailed,
        )
    }

    private fun isHttp(href: String): Boolean =
        href.startsWith("http://") || href.startsWith("https://")
}
