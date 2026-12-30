package com.nuvio.app.features.downloads

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey

internal actual object DownloadsStorage {
    private const val preferencesName = "nuvio_downloads"
    private const val payloadKey = "downloads_payload"
    private const val preferredResolutionKey = "preferred_download_resolution"
    private const val profilesKey = "download_profiles"
    private const val maxConcurrentKey = "max_concurrent_downloads"
    private const val fullEpisodeListKey = "save_full_episode_list"
    private const val storageVolumeKey = "download_storage_volume"

    private const val pendingDeletesKey = "downloads_pending_deletes"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey), null)

    actual fun loadPayload(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey, profileId), null)

    actual fun savePayload(payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey), payload)
            ?.apply()
    }

    actual fun savePayload(profileId: Int, payload: String?) {
        preferences?.edit()?.putString(ProfileScopedKey.of(payloadKey, profileId), payload)?.apply()
    }

    // A device-wide setting, so it is not scoped to the active profile.
    actual fun loadMaxConcurrentDownloads(): Int? =
        preferences?.takeIf { it.contains(maxConcurrentKey) }?.getInt(maxConcurrentKey, 0)

    actual fun loadSaveFullEpisodeList(): Boolean? =
        preferences?.takeIf { it.contains(fullEpisodeListKey) }?.getBoolean(fullEpisodeListKey, true)

    actual fun saveSaveFullEpisodeList(value: Boolean) {
        preferences?.edit()?.putBoolean(fullEpisodeListKey, value)?.apply()
    }

    // A device-wide setting, so it is not scoped to the active profile.
    actual fun loadStorageVolumeId(): String? = preferences?.getString(storageVolumeKey, null)

    actual fun saveStorageVolumeId(value: String) {
        preferences?.edit()?.putString(storageVolumeKey, value)?.apply()
    }

    actual fun loadPendingDeletes(): String? = preferences?.getString(pendingDeletesKey, null)

    actual fun savePendingDeletes(payload: String?) {
        preferences?.edit()?.putString(pendingDeletesKey, payload)?.apply()
    }

    // Device-wide, like the other download settings.
    actual fun loadProfilesPayload(): String? = preferences?.getString(profilesKey, null)

    actual fun saveProfilesPayload(payload: String) {
        preferences?.edit()?.putString(profilesKey, payload)?.apply()
    }

    actual fun loadPreferredResolution(): Int? =
        preferences?.takeIf { it.contains(preferredResolutionKey) }?.getInt(preferredResolutionKey, 0)

    actual fun savePreferredResolution(value: Int) {
        preferences?.edit()?.putInt(preferredResolutionKey, value)?.apply()
    }

    actual fun saveMaxConcurrentDownloads(value: Int) {
        preferences?.edit()?.putInt(maxConcurrentKey, value)?.apply()
    }
}
