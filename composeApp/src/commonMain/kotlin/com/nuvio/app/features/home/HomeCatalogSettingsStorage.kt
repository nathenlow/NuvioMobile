package com.nuvio.app.features.home

internal expect object HomeCatalogSettingsStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
    fun loadSyncMarker(profileId: Int): String?
    fun saveSyncMarker(profileId: Int, marker: String)
}
