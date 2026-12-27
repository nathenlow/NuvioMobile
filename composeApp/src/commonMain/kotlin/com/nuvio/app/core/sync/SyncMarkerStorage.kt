package com.nuvio.app.core.sync

/** What each profile still has to upload, kept apart from the settings it is about. */
internal expect object SyncMarkerStorage {
    fun load(name: String, profileId: Int): String?
    fun save(name: String, profileId: Int, marker: String)
}
