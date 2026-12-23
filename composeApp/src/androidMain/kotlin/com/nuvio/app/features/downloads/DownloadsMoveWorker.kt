package com.nuvio.app.features.downloads

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nuvio.app.core.build.AppFeaturePolicy
import kotlinx.coroutines.delay

/**
 * Holds the app in the foreground while downloads are moved between storages, and shows how far it
 * is. The moving itself is done by the repository; this only follows it.
 */
class DownloadsMoveWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        DownloadsLiveStatusPlatform.initialize(applicationContext)
        var foreground = false
        while (true) {
            val state = DownloadsRepository.storageMigration.value
            if (!state.running) return Result.success()
            if (!foreground && AppFeaturePolicy.downloadForegroundServiceEnabled) {
                setForeground(
                    ForegroundInfo(
                        DownloadsLiveStatusPlatform.moveNotificationId,
                        DownloadsLiveStatusPlatform.buildMoveNotification(applicationContext, state),
                        if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
                    ),
                )
                foreground = true
            } else {
                DownloadsLiveStatusPlatform.notifyMove(state)
            }
            delay(1_000)
        }
    }

    companion object {
        fun start(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "nuvio-storage-move",
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<DownloadsMoveWorker>().build(),
            )
        }
    }
}
