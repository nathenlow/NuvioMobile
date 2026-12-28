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
        ShadowEnvironment.setExternalStorageState(card, Environment.MEDIA_MOUNTED)
    }

    override fun getApplicationContext(): Context = this

    override fun getExternalFilesDirs(type: String?): Array<File?> = arrayOf(super.getExternalFilesDir(type), card)
}
