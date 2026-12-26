package com.nuvio.app.features.collection

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

actual object CollectionStorage {
    private const val payloadKey = "collections_payload"
    private const val syncMarkerKey = "collections_sync_marker"

    actual fun loadPayload(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey, profileId))

    actual fun savePayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(payloadKey))
    }

    actual fun loadSyncMarker(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(syncMarkerKey, profileId))

    actual fun saveSyncMarker(profileId: Int, marker: String) {
        NSUserDefaults.standardUserDefaults.setObject(marker, forKey = ProfileScopedKey.of(syncMarkerKey, profileId))
    }
}
