package io.theficos.ereader.data.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    /**
     * Required for expedited work on API < 31. There, WorkManager backs an
     * expedited request with a foreground service and calls this to obtain
     * the notification to display; the default `CoroutineWorker`
     * implementation throws `IllegalStateException("Not implemented")`,
     * which crashed the app on Android 9–11 (issue #78). On API 31+
     * expedited work uses JobScheduler and this is never called.
     */
    override suspend fun getForegroundInfo(): ForegroundInfo =
        createForegroundInfo(applicationContext)

    private fun createForegroundInfo(context: Context): ForegroundInfo {
        // minSdk is 26, so the channel API is always available.
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.sync_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply { setShowBadge(false) }
        manager.createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.sync_notification))
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    override suspend fun doWork(): Result {
        val deps = SyncDependencies.holder ?: run {
            Log.w(TAG, "doWork: dependencies not initialised")
            return Result.failure()
        }
        Log.i(TAG, "doWork: starting sync")
        val outcome = deps.orchestrator.runOnce()
        Log.i(TAG, "doWork: outcome=${outcome.javaClass.simpleName}")
        return when (outcome) {
            is SyncResult.Success -> Result.success()
            is SyncResult.NetworkFailure -> Result.retry()
            is SyncResult.HttpFailure ->
                if (outcome.code in listOf(409, 413, 422)) Result.failure() else Result.retry()
            is SyncResult.Unauthorized -> Result.failure()
        }
    }

    private companion object {
        const val TAG = "QuireSync"
        const val CHANNEL_ID = "quire-sync"
        const val NOTIFICATION_ID = 4201
    }
}

object SyncDependencies {
    @Volatile var holder: Holder? = null
    data class Holder(val orchestrator: SyncOrchestrator)
}

/** What the queued sync is doing, for the screen with the "Sync now" button. */
enum class SyncWork { IDLE, WAITING, RUNNING }

internal fun syncWorkOf(infos: List<WorkInfo>): SyncWork = when {
    infos.any { it.state == WorkInfo.State.RUNNING } -> SyncWork.RUNNING
    // Work that failed before waits for its next try, not for a connection.
    infos.any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount == 0 } -> SyncWork.WAITING
    else -> SyncWork.IDLE
}

object SyncEnqueuer {
    private const val UNIQUE_NAME = "quire-progress-sync"

    /**
     * Enqueue a sync.
     *
     * @param replaceExisting `true` for user-initiated "Sync now" — preempts any pending or
     *  backed-off retry of the same work so the tap actually does something. `false` for
     *  ambient triggers (library resume, reader pause), where deduping is fine.
     */
    fun enqueue(context: Context, expedited: Boolean = false, replaceExisting: Boolean = false) =
        schedule(context, expedited, if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)

    /** A running sync may already have read its snapshot before the last page was saved. */
    fun enqueueAfterCommit(context: Context) =
        schedule(context, expedited = true, policy = ExistingWorkPolicy.APPEND_OR_REPLACE)

    fun observe(context: Context): Flow<SyncWork> =
        WorkManager.getInstance(context.applicationContext).getWorkInfosForUniqueWorkFlow(UNIQUE_NAME)
            .map(::syncWorkOf).distinctUntilChanged()

    private fun schedule(context: Context, expedited: Boolean, policy: ExistingWorkPolicy) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .apply { if (expedited) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(UNIQUE_NAME, policy, req)
    }
}
