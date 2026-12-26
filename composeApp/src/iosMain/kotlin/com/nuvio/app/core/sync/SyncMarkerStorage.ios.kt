package com.nuvio.app.core.sync

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

internal actual object SyncMarkerStorage {
    actual fun load(name: String, profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(name, profileId))

    actual fun save(name: String, profileId: Int, marker: String) {
        NSUserDefaults.standardUserDefaults.setObject(marker, forKey = ProfileScopedKey.of(name, profileId))
    }
}
