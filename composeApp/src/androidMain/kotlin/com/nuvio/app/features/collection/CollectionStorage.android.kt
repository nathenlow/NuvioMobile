package com.nuvio.app.features.collection

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

actual object CollectionStorage {
    private const val preferencesName = "nuvio_collections"
    private const val payloadKey = "collections_payload"
    private const val syncMarkerKey = "collections_sync_marker"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey, profileId), null)

    actual fun savePayload(payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey), payload)
            ?.apply()
    }

    actual fun loadSyncMarker(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(syncMarkerKey, profileId), null)

    actual fun saveSyncMarker(profileId: Int, marker: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(syncMarkerKey, profileId), marker)
            ?.apply()
    }
}
