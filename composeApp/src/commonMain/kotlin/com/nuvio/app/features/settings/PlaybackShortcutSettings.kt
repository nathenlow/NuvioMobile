package com.nuvio.app.features.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerShortcutAction
import com.nuvio.app.features.player.PlayerShortcutKeys
import com.nuvio.app.features.player.PlayerShortcuts
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlaybackShortcutSettings(
    isTablet: Boolean,
    shortcuts: PlayerShortcuts,
) {
    var editing by remember { mutableStateOf<PlayerShortcutAction?>(null) }
    SettingsSection(
        title = stringResource(Res.string.settings_playback_page_shortcuts),
        isTablet = isTablet,
    ) {
        SettingsGroup(isTablet = isTablet) {
            PlayerShortcutAction.entries.forEach { action ->
                SettingsNavigationRow(
                    title = stringResource(action.labelRes),
                    description = shortcuts.keysFor(action)
                        .joinToString(", ", transform = PlayerShortcutKeys::labelOf)
                        .ifEmpty { stringResource(Res.string.player_shortcut_not_set) },
                    isTablet = isTablet,
                    onClick = { editing = action },
                )
                SettingsGroupDivider(isTablet = isTablet)
            }
            SettingsNavigationRow(
                title = stringResource(Res.string.player_shortcut_reset_all),
                description = null,
                enabled = !shortcuts.isDefault,
                isTablet = isTablet,
                onClick = { PlayerSettingsRepository.setShortcuts(PlayerShortcuts()) },
            )
        }
    }
    editing?.let { action ->
        ShortcutDialog(
            action = action,
            shortcuts = shortcuts,
            onChange = PlayerSettingsRepository::setShortcuts,
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun ShortcutDialog(
    action: PlayerShortcutAction,
    shortcuts: PlayerShortcuts,
    onChange: (PlayerShortcuts) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val focusRequester = remember { FocusRequester() }
    var takenFrom by remember { mutableStateOf<Pair<String, PlayerShortcutAction>?>(null) }
    LaunchedEffect(focusRequester) { focusRequester.requestFocus() }

    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(action.labelRes),
        message = stringResource(Res.string.player_shortcut_press_key),
        // Comes before the buttons and the dialog itself, so that Enter, Space and Esc can be shortcuts too.
        modifier = Modifier.onPreviewKeyEvent { event ->
            val key = PlayerShortcutKeys.idOf(event.key) ?: return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown && key !in shortcuts.keysFor(action)) {
                takenFrom = shortcuts.conflictFor(action, key)?.let { key to it }
                onChange(shortcuts.withKey(action, key))
            }
            true
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp)
                .focusRequester(focusRequester)
                .focusable()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val keys = shortcuts.keysFor(action)
            if (keys.isEmpty()) {
                Text(
                    text = stringResource(Res.string.player_shortcut_not_set),
                    style = MaterialTheme.typography.bodyLarge,
                    color = tokens.colors.textMuted,
                )
            }
            keys.forEach { key ->
                val label = PlayerShortcutKeys.labelOf(key)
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
                            onChange(shortcuts.withoutKey(action, key))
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
                    PlayerShortcutKeys.labelOf(key),
                    stringResource(other.labelRes),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textSecondary,
            )
        }
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_reset),
                enabled = shortcuts.keysFor(action) != action.defaultKeys,
                onClick = {
                    takenFrom = null
                    onChange(shortcuts.withDefaults(action))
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
