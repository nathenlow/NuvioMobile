package com.nuvio.app.features.player

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Shortcuts for some devices. An action without keys of its own uses those of the universal profile. */
data class PlayerShortcutProfile(
    val id: String,
    val name: String,
    val keys: Map<PlayerShortcutAction, List<String>> = emptyMap(),
)

/**
 * A keyboard, remote or gamepad that was connected before. It can have several profiles, and a profile can
 * have several devices. Without an active profile the device uses the universal one.
 */
@Serializable
data class PlayerShortcutDevice(
    val id: String,
    val name: String,
    val profileIds: List<String> = emptyList(),
    val activeProfileId: String? = null,
)

/** The universal shortcuts, the other profiles, and which device uses which. */
data class PlayerShortcutSetup(
    val universal: PlayerShortcuts = PlayerShortcuts(),
    val profiles: List<PlayerShortcutProfile> = emptyList(),
    val devices: List<PlayerShortcutDevice> = emptyList(),
) {
    fun profile(id: String?): PlayerShortcutProfile? = profiles.firstOrNull { it.id == id }

    fun device(id: String?): PlayerShortcutDevice? = devices.firstOrNull { it.id == id }

    /**
     * The active profile of a device; null is the universal one. When the active one was deleted on another
     * phone, another profile of the device takes its place.
     */
    fun activeProfile(device: PlayerShortcutDevice): PlayerShortcutProfile? = device.activeProfileId?.let { active ->
        profile(active) ?: device.profileIds.firstNotNullOfOrNull(::profile)
    }

    /** The keys of a profile on top of the universal ones; null is the universal profile. */
    fun shortcutsOf(profileId: String?): PlayerShortcuts =
        profile(profileId)?.let { PlayerShortcuts(it.keys, base = universal) } ?: universal

    /**
     * The shortcuts of the active profile. The keys that switch profile in the other profiles of the device, and
     * in the universal one, work too, unless the active one uses them: otherwise a device could not leave a profile without such a key.
     */
    fun shortcutsFor(deviceId: String?): PlayerShortcuts {
        val device = device(deviceId) ?: return universal
        val activeId = activeProfile(device)?.id
        val active = shortcutsOf(activeId)
        val switch = PlayerShortcutAction.SwitchProfile
        val otherSwitchKeys = (device.profileIds.filter { profile(it) != null } + null)
            .filter { it != activeId }
            .flatMap { shortcutsOf(it).keysFor(switch) }
            .filter { active.tapActionFor(it) == null && active.heldActionFor(it) == null }
        if (otherSwitchKeys.isEmpty()) return active
        return active.copy(changed = active.changed + (switch to (active.keysFor(switch) + otherSwitchKeys).distinct()))
    }

    /** Changes nothing when the profile no longer exists. */
    fun withShortcuts(profileId: String?, shortcuts: PlayerShortcuts): PlayerShortcutSetup =
        if (profileId == null) {
            copy(universal = shortcuts)
        } else {
            copy(profiles = profiles.map { if (it.id == profileId) it.copy(keys = shortcuts.changed) else it })
        }

    fun withProfile(profile: PlayerShortcutProfile): PlayerShortcutSetup =
        copy(profiles = if (profile(profile.id) == null) profiles + profile else profiles.map { if (it.id == profile.id) profile else it })

    fun withoutProfile(profileId: String): PlayerShortcutSetup = copy(
        profiles = profiles.filterNot { it.id == profileId },
        devices = devices.map { it.unlinked(profileId) },
    )

    /** Keeps what is known about a device; only its name may have changed. */
    fun withSeenDevices(seen: List<ConnectedShortcutDevice>): PlayerShortcutSetup {
        val names = seen.associate { it.id to it.name }
        return copy(
            devices = devices.map { device -> names[device.id]?.let { device.copy(name = it) } ?: device } +
                names.filterKeys { device(it) == null }.map { (id, name) -> PlayerShortcutDevice(id, name) },
        )
    }

    fun withoutDevice(deviceId: String): PlayerShortcutSetup = copy(devices = devices.filterNot { it.id == deviceId })

    /** Makes a profile the active one of a device, and links them; null is the universal profile. */
    fun activate(deviceId: String, profileId: String?): PlayerShortcutSetup = changeDevice(deviceId) { device ->
        device.copy(
            profileIds = (device.profileIds + listOfNotNull(profileId)).distinct(),
            activeProfileId = profileId,
        )
    }

    fun unlink(deviceId: String, profileId: String): PlayerShortcutSetup =
        changeDevice(deviceId) { it.unlinked(profileId) }

    /**
     * Goes to the next profile of a device. With a single profile it goes back and forth between that and the
     * universal one. Null when the device has no profiles.
     */
    fun switchProfile(deviceId: String?): PlayerShortcutSetup? {
        val device = device(deviceId) ?: return null
        val linked: List<String?> = device.profileIds.filter { profile(it) != null }
        if (linked.isEmpty()) return null
        val choices = if (linked.size == 1) linked + null else linked
        val active = activeProfile(device)?.id
        return activate(device.id, choices[(choices.indexOf(active) + 1) % choices.size])
    }

    private fun changeDevice(id: String, change: (PlayerShortcutDevice) -> PlayerShortcutDevice): PlayerShortcutSetup =
        copy(devices = devices.map { if (it.id == id) change(it) else it })

    private fun PlayerShortcutDevice.unlinked(profileId: String): PlayerShortcutDevice {
        val remaining = profileIds - profileId
        return copy(
            profileIds = remaining,
            activeProfileId = if (activeProfileId == profileId) remaining.firstOrNull() else activeProfileId,
        )
    }

    fun encodeProfiles(): String =
        Json.encodeToString(profiles.map { SavedProfile(it.id, it.name, encodeShortcutKeys(it.keys)) })

    fun encodeDevices(): String = Json.encodeToString(devices)

    companion object {
        fun decode(universal: String?, profiles: String?, devices: String?) = PlayerShortcutSetup(
            universal = PlayerShortcuts.decode(universal),
            profiles = decodeList<SavedProfile>(profiles).distinctBy { it.id }.map { saved ->
                PlayerShortcutProfile(saved.id, saved.name, decodeShortcutKeys(saved.keys))
            },
            devices = decodeList<PlayerShortcutDevice>(devices).distinctBy { it.id },
        )

        @OptIn(ExperimentalUuidApi::class)
        fun newProfileId(): String = Uuid.random().toString()

        private inline fun <reified T> decodeList(value: String?): List<T> =
            value?.takeIf(String::isNotBlank)
                ?.let { runCatching { savedJson.decodeFromString<List<T>>(it) }.getOrNull() }
                .orEmpty()
    }
}

@Serializable
private data class SavedProfile(val id: String, val name: String, val keys: Map<String, List<String>> = emptyMap())

private val savedJson = Json { ignoreUnknownKeys = true }
