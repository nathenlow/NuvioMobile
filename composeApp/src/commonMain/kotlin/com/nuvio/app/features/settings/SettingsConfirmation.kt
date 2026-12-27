package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.core.ui.NuvioStatusModal
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import org.jetbrains.compose.resources.stringResource

/** The returned function asks the question; [onConfirmed] runs only once the user says yes. */
@Composable
internal fun rememberConfirmation(
    title: String,
    message: String,
    confirmText: String,
    onConfirmed: () -> Unit,
): () -> Unit {
    var visible by remember { mutableStateOf(false) }
    NuvioStatusModal(
        title = title,
        message = message,
        isVisible = visible,
        destructive = true,
        confirmText = confirmText,
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = {
            visible = false
            onConfirmed()
        },
        onDismiss = { visible = false },
    )
    return remember { { visible = true } }
}
