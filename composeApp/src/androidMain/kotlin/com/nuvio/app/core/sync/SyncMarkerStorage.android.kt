package com.nuvio.app.core.sync

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object SyncMarkerStorage {
    private const val preferencesName = "nuvio_sync_markers"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun load(name: String, profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(name, profileId), null)

    actual fun save(name: String, profileId: Int, marker: String) {
        preferences?.edit()?.putString(ProfileScopedKey.of(name, profileId), marker)?.apply()
    }
}
