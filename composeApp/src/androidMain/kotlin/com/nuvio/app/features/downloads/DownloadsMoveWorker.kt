package com.nuvio.app.features.downloads

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nuvio.app.core.build.AppFeaturePolicy
import kotlinx.coroutines.CancellationException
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
                foreground = holdForeground(state)
            }
            if (!foreground) DownloadsLiveStatusPlatform.notifyMove(state)
            delay(1_000)
        }
    }

    /**
     * Android 12 and up refuses this while the app is out of sight. The move goes on without it, and
     * this is asked again until it is allowed.
     */
    private suspend fun holdForeground(state: StorageMigrationState): Boolean = try {
        setForeground(
            ForegroundInfo(
                DownloadsLiveStatusPlatform.moveNotificationId,
                DownloadsLiveStatusPlatform.buildMoveNotification(applicationContext, state),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            ),
        )
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: IllegalStateException) {
        Log.w("Downloads", "Moving without a foreground service", error)
        false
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
