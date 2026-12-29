package io.theficos.ereader.data.library.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import io.theficos.ereader.data.library.LibraryHttpException
import io.theficos.ereader.data.library.UploadResult
import java.io.IOException

/** WorkManager provides retry/backoff; all shelf reconciliation lives in the shared synchronizer. */
class LibraryMirrorPushWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val holder = LibraryMirrorPushDependencies.holder
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, holder?.channelName?.invoke() ?: CHANNEL_ID,
            NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(holder?.notificationTitle?.invoke()).setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true).setPriority(NotificationCompat.PRIORITY_LOW).build()
        return ForegroundInfo(4202, notification)
    }

    override suspend fun doWork(): Result {
        val run = LibraryMirrorPushDependencies.holder?.run ?: return Result.failure()
        return try {
            run()
            Result.success()
        } catch (error: LibraryHttpException) {
            if (error.code == 429 || error.code in 500..599) Result.retry() else Result.failure()
        } catch (_: IOException) {
            Result.retry()
        }
    }

    private companion object { const val CHANNEL_ID = "quire-library-sync" }
}

object LibraryMirrorPushDependencies {
    @Volatile var holder: Holder? = null
    class Holder(
        val channelName: () -> String,
        val notificationTitle: () -> String,
        val run: suspend () -> UploadResult,
    )
}
