package com.nuvio.app.features.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.ProfileStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The buttons of the download notification. They act on the whole queue. */
class DownloadsNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext
        // A long queue takes a while to stop, which this method may not.
        val pending = goAsync()
        scope.launch {
            try {
                perform(action, appContext)
            } finally {
                pending?.finish()
            }
        }
    }

    private fun perform(action: String, appContext: Context) {
        val scheduler = DownloadsPlatformDownloader.scheduler(appContext)
        DownloadsStorage.initialize(appContext)
        DownloadsPlatformDownloader.initialize(appContext)
        DownloadsLiveStatusPlatform.initialize(appContext)
        // Without the app's screens the active profile is not known yet, and its downloads would not be the ones listed.
        ProfileStorage.initialize(appContext)
        ProfileRepository.restoreActiveProfileId()
        DownloadsRepository.ensureLoaded()

        when (action) {
            actionPauseAll -> {
                scheduler.store.transfers.value.values
                    .filter { it.item.status == DownloadStatus.Downloading }
                    .forEach { scheduler.pause(it.item.fileName, withAll = true) }
                DownloadsRepository.pauseActiveDownloads()
            }
            actionResumeAll -> {
                val listed = DownloadsRepository.uiState.value.items.mapTo(hashSetOf()) { it.id }
                // Another profile's downloads only when they were stopped from here.
                val managed = scheduler.store.transfers.value.values
                    .filter { it.item.status == DownloadStatus.Paused || it.item.status == DownloadStatus.Failed }
                    .filter { it.item.id in listed || it.pausedWithAll }
                    // These start by themselves when their card or drive is back.
                    .filterNot { it.item.waitingForDrive && !scheduler.isStorageConnected(it.item) }
                managed.forEach {
                    scheduler.enqueue(it.item)
                    DownloadsRepository.reattachBackgroundDownload(it.item.id)
                }
                val managedIds = managed.map { it.item.id }.toSet()
                DownloadsRepository.uiState.value.items
                    .filter { (it.status == DownloadStatus.Paused || it.status == DownloadStatus.Failed) && it.id !in managedIds }
                    .filterNot(DownloadsRepository::needsMissingStorage)
                    .forEach { DownloadsRepository.resumeDownload(it.id) }
            }
            actionCancelAll -> {
                DownloadsRepository.cancelUnfinishedDownloads()
                // What is left running belongs to other profiles, and was in the notification too.
                DownloadsRepository.cancelOtherProfilesDownloads(
                    scheduler.store.transfers.value.values
                        .filter { it.item.status == DownloadStatus.Downloading }
                        .mapTo(hashSetOf()) { it.item.fileName },
                )
            }
            actionCancelMove -> {
                DownloadsRepository.cancelStorageMove()
                DownloadsLiveStatusPlatform.cancelMoveNotification()
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        const val actionCancelMove = "com.nuvio.app.downloads.action.CANCEL_MOVE"
        const val actionPauseAll = "com.nuvio.app.downloads.action.PAUSE_ALL"
        const val actionResumeAll = "com.nuvio.app.downloads.action.RESUME_ALL"
        const val actionCancelAll = "com.nuvio.app.downloads.action.CANCEL_ALL"
    }
}
