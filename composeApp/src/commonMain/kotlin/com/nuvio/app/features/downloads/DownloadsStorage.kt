package com.nuvio.app.features.downloads

internal expect object DownloadsStorage {
    fun loadPayload(): String?
    fun loadPayload(profileId: Int): String?
    fun savePayload(payload: String)
    /** With null the profile's list is removed. */
    fun savePayload(profileId: Int, payload: String?)
    fun loadMaxConcurrentDownloads(): Int?
    fun saveMaxConcurrentDownloads(value: Int)
    fun loadSaveFullEpisodeList(): Boolean?
    fun saveSaveFullEpisodeList(value: Boolean)
    fun loadPreferredResolution(): Int?
    fun savePreferredResolution(value: Int)
    fun loadProfilesPayload(): String?
    fun saveProfilesPayload(payload: String)
    fun loadStorageVolumeId(): String?
    fun saveStorageVolumeId(value: String)
    /** The videos still to be deleted, whichever profile they belonged to. */
    fun loadPendingDeletes(): String?
    fun savePendingDeletes(payload: String?)
}
