package com.nuvio.app.features.collection

import com.nuvio.app.features.profiles.ProfileRepository

internal expect object CollectionStorage {
    fun loadPayload(profileId: Int = ProfileRepository.activeProfileId): String?
    fun savePayload(payload: String)
    fun loadSyncMarker(profileId: Int): String?
    fun saveSyncMarker(profileId: Int, marker: String)
}
