package com.nuvio.app.features.home

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

actual object HomeCatalogSettingsStorage {
    private const val payloadKey = "catalog_settings_payload"
    private const val syncMarkerKey = "catalog_settings_sync_marker"

    actual fun loadPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey))

    actual fun savePayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(payloadKey))
    }

    actual fun loadSyncMarker(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(syncMarkerKey, profileId))

    actual fun saveSyncMarker(profileId: Int, marker: String) {
        NSUserDefaults.standardUserDefaults.setObject(marker, forKey = ProfileScopedKey.of(syncMarkerKey, profileId))
    }
}
