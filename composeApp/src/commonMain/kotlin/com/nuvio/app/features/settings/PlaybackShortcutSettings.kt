package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogOption
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.player.ConnectedShortcutDevice
import com.nuvio.app.features.player.GamepadButtons
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerShortcutAction
import com.nuvio.app.features.player.PlayerShortcutDevice
import com.nuvio.app.features.player.PlayerShortcutKeys
import com.nuvio.app.features.player.PlayerShortcutProfile
import com.nuvio.app.features.player.PlayerShortcutRecorder
import com.nuvio.app.features.player.PlayerShortcutSetup
import com.nuvio.app.features.player.PlayerShortcutTrigger
import com.nuvio.app.features.player.PlayerShortcuts
import com.nuvio.app.features.player.isCancelled
import com.nuvio.app.features.player.keepsKeyboardFocus
import com.nuvio.app.features.player.rememberConnectedShortcutDevices
import com.nuvio.app.features.player.repeatsGamepadButton
import com.nuvio.app.features.player.shortcutDevice
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private sealed interface ShortcutSettingsDialog {
    data class Keys(val action: PlayerShortcutAction, val profileId: String?) : ShortcutSettingsDialog
    data class Device(val id: String) : ShortcutSettingsDialog

    /** Names a new or existing profile. */
    data class Name(val profile: PlayerShortcutProfile) : ShortcutSettingsDialog
    data class Delete(val profile: PlayerShortcutProfile) : ShortcutSettingsDialog
    data class ResetAll(val profileId: String?) : ShortcutSettingsDialog
}

@Composable
internal fun PlaybackShortcutSettings(
    isTablet: Boolean,
    setup: PlayerShortcutSetup,
    connectedDevices: List<ConnectedShortcutDevice> = rememberConnectedShortcutDevices(),
) {
    var dialog by remember { mutableStateOf<ShortcutSettingsDialog?>(null) }
    var selectedProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val profile = setup.profile(selectedProfileId)
    val shortcuts = setup.shortcutsOf(profile?.id)
    LaunchedEffect(connectedDevices) { PlayerSettingsRepository.rememberShortcutDevices(connectedDevices) }

    Column(verticalArrangement = Arrangement.spacedBy(if (isTablet) 18.dp else 12.dp)) {
        SettingsSection(title = stringResource(Res.string.player_shortcut_devices), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                DeviceRows(isTablet, setup, connectedDevices) { dialog = ShortcutSettingsDialog.Device(it) }
            }
        }
        SettingsSection(title = stringResource(Res.string.player_shortcut_profiles), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                ProfileRows(
                    isTablet = isTablet,
                    setup = setup,
                    selected = profile,
                    onSelect = { selectedProfileId = it },
                    onDialog = { dialog = it },
                )
            }
        }
        SettingsSection(
            title = profile?.name ?: stringResource(Res.string.player_shortcut_profile_universal),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                PlayerShortcutAction.entries.forEach { action ->
                    val keys = shortcuts.keysFor(action)
                        .map { shortcutLabel(it) }
                        .joinToString(", ")
                        .ifEmpty { stringResource(Res.string.player_shortcut_not_set) }
                    SettingsNavigationRow(
                        title = stringResource(action.labelRes),
                        description = if (
                            profile != null && action !in shortcuts.changed &&
                            shortcuts.keysFor(action) == shortcuts.inheritedKeysFor(action)
                        ) {
                            stringResource(Res.string.player_shortcut_from_universal, keys)
                        } else {
                            keys
                        },
                        isTablet = isTablet,
                        onClick = { dialog = ShortcutSettingsDialog.Keys(action, profile?.id) },
                    )
                    SettingsGroupDivider(isTablet = isTablet)
                }
                SettingsNavigationRow(
                    title = stringResource(Res.string.player_shortcut_reset_all),
                    description = null,
                    enabled = shortcuts.changed.isNotEmpty(),
                    isTablet = isTablet,
                    onClick = { dialog = ShortcutSettingsDialog.ResetAll(profile?.id) },
                )
            }
        }
    }

    val dismiss = { dialog = null }
    when (val open = dialog) {
        // Without the check, a profile that a sync just deleted would pass its new keys on to the universal one.
        is ShortcutSettingsDialog.Keys -> if (open.profileId == profile?.id) ShortcutDialog(
            action = open.action,
            shortcuts = shortcuts,
            resetLabel = stringResource(
                if (profile == null) Res.string.action_reset else Res.string.player_shortcut_use_universal,
            ),
            onChange = { change ->
                PlayerSettingsRepository.updateShortcuts { latest ->
                    latest.withShortcuts(open.profileId, change(latest.shortcutsOf(open.profileId)))
                }
            },
            onDismiss = dismiss,
        )
        is ShortcutSettingsDialog.Device -> setup.device(open.id)?.let { device ->
            DeviceDialog(
                setup = setup,
                device = device,
                isConnected = connectedDevices.any { it.id == device.id },
                onDismiss = dismiss,
            )
        }
        is ShortcutSettingsDialog.Name -> ProfileNameDialog(
            name = open.profile.name,
            onSave = { name ->
                PlayerSettingsRepository.updateShortcuts { latest ->
                    latest.withProfile((latest.profile(open.profile.id) ?: open.profile).copy(name = name))
                }
                selectedProfileId = open.profile.id
                dialog = null
            },
            onDismiss = dismiss,
        )
        is ShortcutSettingsDialog.Delete -> DialogSurface(
            onDismissRequest = dismiss,
            title = stringResource(Res.string.action_delete_confirm_title),
            message = open.profile.name,
        ) {
            DialogButtons {
                DialogButton(text = stringResource(Res.string.action_cancel), onClick = dismiss)
                DialogButton(
                    text = stringResource(Res.string.action_delete),
                    style = DialogButtonStyle.Destructive,
                    onClick = {
                        PlayerSettingsRepository.updateShortcuts { it.withoutProfile(open.profile.id) }
                        selectedProfileId = null
                        dialog = null
                    },
                )
            }
        }
        is ShortcutSettingsDialog.ResetAll -> DialogSurface(
            onDismissRequest = dismiss,
            title = stringResource(Res.string.player_shortcut_reset_all),
            message = setup.profile(open.profileId)?.name
                ?: stringResource(Res.string.player_shortcut_profile_universal),
        ) {
            DialogButtons {
                DialogButton(text = stringResource(Res.string.action_cancel), onClick = dismiss)
                DialogButton(
                    text = stringResource(Res.string.player_shortcut_reset),
                    style = DialogButtonStyle.Destructive,
                    onClick = {
                        PlayerSettingsRepository.updateShortcuts { latest ->
                            latest.withShortcuts(
                                open.profileId,
                                latest.shortcutsOf(open.profileId).copy(changed = emptyMap()),
                            )
                        }
                        dialog = null
                    },
                )
            }
        }
        null -> Unit
    }
}

@Composable
private fun DeviceRows(
    isTablet: Boolean,
    setup: PlayerShortcutSetup,
    connectedDevices: List<ConnectedShortcutDevice>,
    onClick: (String) -> Unit,
) {
    if (setup.devices.isEmpty()) {
        Text(
            text = stringResource(Res.string.player_shortcut_devices_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textMuted,
            modifier = Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = if (isTablet) 16.dp else 14.dp),
        )
    }
    val connectedIds = connectedDevices.map { it.id }.toSet()
    setup.devices.sortedByDescending { it.id in connectedIds }.forEachIndexed { index, device ->
        if (index > 0) SettingsGroupDivider(isTablet = isTablet)
        val profileName = setup.activeProfile(device)?.name
            ?: stringResource(Res.string.player_shortcut_profile_universal)
        SettingsNavigationRow(
            title = device.name,
            description = if (device.id in connectedIds) {
                stringResource(Res.string.player_shortcut_device_connected, profileName)
            } else {
                profileName
            },
            isTablet = isTablet,
            onClick = { onClick(device.id) },
        )
    }
}

@Composable
private fun ProfileRows(
    isTablet: Boolean,
    setup: PlayerShortcutSetup,
    selected: PlayerShortcutProfile?,
    onSelect: (String?) -> Unit,
    onDialog: (ShortcutSettingsDialog) -> Unit,
) {
    val universalName = stringResource(Res.string.player_shortcut_profile_universal)
    val copyName = stringResource(Res.string.player_shortcut_profile_copy_name, selected?.name ?: universalName)
    val linkedDevices = setup.devices.filter { selected?.id in it.profileIds }.joinToString(", ") { it.name }
    SettingsChipRow(
        title = selected?.name ?: universalName,
        description = stringResource(
            when {
                selected == null -> Res.string.player_shortcut_profile_universal_description
                selected.keys.size < PlayerShortcutAction.entries.size -> Res.string.player_shortcut_profile_description
                else -> Res.string.player_shortcut_profile_full_description
            },
        ),
        footer = if (linkedDevices.isEmpty()) null else stringResource(Res.string.player_shortcut_profile_linked_to, linkedDevices),
        isTablet = isTablet,
    ) {
        Chip(label = universalName, selected = selected == null, onClick = { onSelect(null) })
        setup.profiles.forEach { profile ->
            Chip(label = profile.name, selected = profile == selected, onClick = { onSelect(profile.id) })
        }
    }
    val actions = buildList<Pair<StringResource, () -> Unit>> {
        add(
            Res.string.player_shortcut_profile_add to {
                onDialog(ShortcutSettingsDialog.Name(PlayerShortcutProfile(PlayerShortcutSetup.newProfileId(), "")))
            },
        )
        add(
            Res.string.player_shortcut_profile_copy to {
                onDialog(
                    ShortcutSettingsDialog.Name(
                        PlayerShortcutProfile(
                            id = PlayerShortcutSetup.newProfileId(),
                            name = copyName,
                            keys = selected?.keys ?: PlayerShortcutAction.entries.associateWith(setup.universal::keysFor),
                        ),
                    ),
                )
            },
        )
        if (selected != null) {
            add(Res.string.player_shortcut_profile_rename to { onDialog(ShortcutSettingsDialog.Name(selected)) })
            add(Res.string.player_shortcut_profile_delete to { onDialog(ShortcutSettingsDialog.Delete(selected)) })
        }
    }
    actions.forEach { (label, onClick) ->
        SettingsGroupDivider(isTablet = isTablet)
        SettingsNavigationRow(title = stringResource(label), description = null, isTablet = isTablet, onClick = onClick)
    }
}

/** Links profiles to a device and chooses the active one. */
@Composable
private fun DeviceDialog(
    setup: PlayerShortcutSetup,
    device: PlayerShortcutDevice,
    isConnected: Boolean,
    onDismiss: () -> Unit,
) {
    val active = setup.activeProfile(device)
    DialogSurface(
        onDismissRequest = onDismiss,
        title = device.name,
        message = stringResource(Res.string.player_shortcut_device_message),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DialogOption(
                text = stringResource(Res.string.player_shortcut_profile_universal),
                selected = active == null,
                onClick = { PlayerSettingsRepository.updateShortcuts { it.activate(device.id, null) } },
            )
            setup.profiles.forEach { profile ->
                val isLinked = profile.id in device.profileIds
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DialogOption(
                        text = profile.name,
                        description = if (isLinked) stringResource(Res.string.player_shortcut_device_linked) else null,
                        selected = profile == active,
                        onClick = { PlayerSettingsRepository.updateShortcuts { it.activate(device.id, profile.id) } },
                        modifier = Modifier.weight(1f),
                    )
                    if (isLinked) {
                        IconButton(
                            onClick = { PlayerSettingsRepository.updateShortcuts { it.unlink(device.id, profile.id) } },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(Res.string.player_shortcut_device_unlink, profile.name),
                                tint = MaterialTheme.nuvio.colors.textMuted,
                            )
                        }
                    }
                }
            }
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.player_shortcut_device_forget),
                // It would come back at once, without its profiles.
                enabled = !isConnected,
                onClick = {
                    PlayerSettingsRepository.updateShortcuts { it.withoutDevice(device.id) }
                    onDismiss()
                },
            )
            DialogButton(
                text = stringResource(Res.string.action_done),
                style = DialogButtonStyle.Primary,
                onClick = onDismiss,
            )
        }
    }
}

@Composable
private fun ProfileNameDialog(name: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var draft by remember { mutableStateOf(name) }
    DialogSurface(onDismissRequest = onDismiss, title = stringResource(Res.string.player_shortcut_profile_name)) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            colors = sheetFieldColors(),
        )
        DialogButtons {
            DialogButton(text = stringResource(Res.string.action_cancel), onClick = onDismiss)
            DialogButton(
                text = stringResource(Res.string.action_save),
                style = DialogButtonStyle.Primary,
                enabled = draft.isNotBlank(),
                onClick = { onSave(draft.trim()) },
            )
        }
    }
}

@Composable
private fun shortcutLabel(id: String): String {
    val trigger = PlayerShortcutTrigger.parse(id) ?: return id
    return if (trigger.isHold) stringResource(Res.string.player_shortcut_hold, trigger.keyLabel) else trigger.keyLabel
}

@Composable
private fun ShortcutDialog(
    action: PlayerShortcutAction,
    shortcuts: PlayerShortcuts,
    resetLabel: String,
    onChange: ((PlayerShortcuts) -> PlayerShortcuts) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    var takenFrom by remember { mutableStateOf<Pair<String, PlayerShortcutAction>?>(null) }
    var addedKey by remember { mutableStateOf<String?>(null) }
    fun addKey(key: String) = onChange { latest ->
        if (key in latest.keysFor(action)) return@onChange latest
        addedKey = key
        takenFrom = latest.conflictFor(action, key)?.let { key to it }
        latest.withKey(action, key)
    }
    val scope = rememberCoroutineScope()
    val currentAddKey by rememberUpdatedState(::addKey)
    val recorder = remember(scope) { PlayerShortcutRecorder(scope) { currentAddKey(action.keyFor(it)) } }
    var isListening by remember { mutableStateOf(false) }

    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(action.labelRes),
        message = stringResource(Res.string.player_shortcut_press_key),
        // Comes before the dialog itself, so that Esc can be a shortcut too. Tab goes to the buttons, where keys
        // work as usual, so that the dialog can be closed without a touch screen.
        modifier = Modifier.onPreviewKeyEvent { event ->
            if (event.repeatsGamepadButton()) return@onPreviewKeyEvent true
            if (!isListening) return@onPreviewKeyEvent false
            val key = PlayerShortcutKeys.idOf(event.key) ?: return@onPreviewKeyEvent false
            val device = event.shortcutDevice()
            device?.let { PlayerSettingsRepository.rememberShortcutDevices(listOf(it)) }
            when {
                event.isCancelled() -> recorder.reset()
                event.type == KeyEventType.KeyDown -> recorder.onKeyDown(key, device?.id, PlayerShortcutKeys.modifiersOf(event))
                event.type == KeyEventType.KeyUp -> recorder.onKeyUp(key, device?.id)
            }
            true
        }.onFocusChanged {
            isListening = it.isFocused
            if (!isListening) recorder.reset()
        }.keepsKeyboardFocus(),
    ) {
        // In here, because on Android a dialog is a window of its own, which gets the events.
        GamepadButtons(onCancel = recorder::reset) { device, key, pressed ->
            if (pressed) recorder.onKeyDown(key, device.id) else recorder.onKeyUp(key, device.id)
        }
        val keys = shortcuts.keysFor(action)
        val scrollState = rememberScrollState()
        LaunchedEffect(keys) {
            if (addedKey == null || keys.lastOrNull() != addedKey) return@LaunchedEffect
            // The list knows its new height after a frame.
            withFrameNanos {}
            scrollState.animateScrollTo(scrollState.maxValue)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 240.dp)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (keys.isEmpty()) {
                Text(
                    text = stringResource(Res.string.player_shortcut_not_set),
                    style = MaterialTheme.typography.bodyLarge,
                    color = tokens.colors.textMuted,
                )
            }
            keys.forEach { key ->
                val label = shortcutLabel(key)
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            takenFrom = null
                            onChange { it.withoutKey(action, key) }
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(Res.string.player_shortcut_remove_key, label),
                            tint = tokens.colors.textMuted,
                        )
                    }
                }
            }
        }
        takenFrom?.let { (key, other) ->
            Text(
                text = stringResource(
                    Res.string.player_shortcut_taken_from,
                    shortcutLabel(key),
                    stringResource(other.labelRes),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textSecondary,
            )
        }
        DialogButtons {
            DialogButton(
                text = resetLabel,
                enabled = action in shortcuts.changed || shortcuts.keysFor(action) != shortcuts.inheritedKeysFor(action),
                onClick = {
                    takenFrom = null
                    onChange { it.withInherited(action) }
                },
            )
            DialogButton(
                text = stringResource(Res.string.action_done),
                style = DialogButtonStyle.Primary,
                onClick = onDismiss,
            )
        }
    }
}
