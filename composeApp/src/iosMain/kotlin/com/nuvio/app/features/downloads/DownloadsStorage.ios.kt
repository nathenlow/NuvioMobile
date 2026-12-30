package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

internal actual object DownloadsStorage {
    private const val payloadKey = "downloads_payload"
    private const val profilesKey = "download_profiles"
    private const val preferredResolutionKey = "preferred_download_resolution"
    private const val maxConcurrentKey = "max_concurrent_downloads"
    private const val fullEpisodeListKey = "save_full_episode_list"

    private const val pendingDeletesKey = "downloads_pending_deletes"

    actual fun loadPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey))

    actual fun loadPayload(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey, profileId))

    actual fun savePayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(payloadKey))
    }

    actual fun savePayload(profileId: Int, payload: String?) {
        val key = ProfileScopedKey.of(payloadKey, profileId)
        if (payload == null) {
            NSUserDefaults.standardUserDefaults.removeObjectForKey(key)
        } else {
            NSUserDefaults.standardUserDefaults.setObject(payload, forKey = key)
        }
    }

    // A device-wide setting, so it is not scoped to the active profile.
    actual fun loadMaxConcurrentDownloads(): Int? {
        val defaults = NSUserDefaults.standardUserDefaults
        return if (defaults.objectForKey(maxConcurrentKey) != null) {
            defaults.integerForKey(maxConcurrentKey).toInt()
        } else {
            null
        }
    }

    actual fun loadSaveFullEpisodeList(): Boolean? {
        val defaults = NSUserDefaults.standardUserDefaults
        return if (defaults.objectForKey(fullEpisodeListKey) != null) defaults.boolForKey(fullEpisodeListKey) else null
    }

    actual fun saveSaveFullEpisodeList(value: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(value, forKey = fullEpisodeListKey)
    }

    actual fun loadPreferredResolution(): Int? {
        val defaults = NSUserDefaults.standardUserDefaults
        return if (defaults.objectForKey(preferredResolutionKey) != null) {
            defaults.integerForKey(preferredResolutionKey).toInt()
        } else {
            null
        }
    }

    actual fun savePreferredResolution(value: Int) {
        NSUserDefaults.standardUserDefaults.setInteger(value.toLong(), forKey = preferredResolutionKey)
    }

    actual fun loadProfilesPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(profilesKey)

    actual fun saveProfilesPayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = profilesKey)
    }

    actual fun loadPendingDeletes(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(pendingDeletesKey)

    actual fun savePendingDeletes(payload: String?) {
        if (payload == null) {
            NSUserDefaults.standardUserDefaults.removeObjectForKey(pendingDeletesKey)
        } else {
            NSUserDefaults.standardUserDefaults.setObject(payload, forKey = pendingDeletesKey)
        }
    }

    // Device-wide, like the other storage settings.
    actual fun loadStorageVolumeId(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("download_storage_volume")

    actual fun saveStorageVolumeId(value: String) {
        NSUserDefaults.standardUserDefaults.setObject(value, forKey = "download_storage_volume")
    }

    actual fun saveMaxConcurrentDownloads(value: Int) {
        NSUserDefaults.standardUserDefaults.setInteger(value.toLong(), forKey = maxConcurrentKey)
    }
}
