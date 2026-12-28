package com.nuvio.app.features.downloads

import android.content.Context
import android.content.ContextWrapper
import android.os.Environment
import java.io.File
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowEnvironment

/** The app with an SD card in the device, which Robolectric has no switch for. */
internal class CardContext : ContextWrapper(RuntimeEnvironment.getApplication()) {
    private val card = File(cacheDir, "card").apply { mkdirs() }

    init {
        connect(true)
    }

    fun connect(connected: Boolean) = ShadowEnvironment.setExternalStorageState(
        card,
        if (connected) Environment.MEDIA_MOUNTED else Environment.MEDIA_UNMOUNTED,
    )

    override fun getApplicationContext(): Context = this

    override fun getExternalFilesDirs(type: String?): Array<File?> = arrayOf(super.getExternalFilesDir(type), card)
}

/** Starts the downloads on [context]. They live as long as the app, so they may still hold another test's device. */
internal fun connectFreshly(context: CardContext) {
    forgetDevice()
    DownloadsStorage.initialize(context)
    DownloadsPlatformDownloader.initialize(context)
    DownloadsRepository.onProfileChanged()
}

internal fun forgetDevice() {
    fun forget(owner: Any, field: String) =
        owner.javaClass.getDeclaredField(field).apply { isAccessible = true }.set(owner, null)
    forget(DownloadsPlatformDownloader, "downloadScheduler")
    forget(DownloadsDrive, "appContext")
    forget(DownloadsRepository, "driveJob")
}
