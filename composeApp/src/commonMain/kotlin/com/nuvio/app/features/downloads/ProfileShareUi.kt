package com.nuvio.app.features.downloads

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.qr.QrCode
import com.nuvio.app.core.ui.NuvioToastController
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_dialog_cancel
import nuvio.composeapp.generated.resources.downloads_dialog_import
import nuvio.composeapp.generated.resources.profile_share_for_autoplay
import nuvio.composeapp.generated.resources.profile_share_for_download
import nuvio.composeapp.generated.resources.profile_share_import_message
import nuvio.composeapp.generated.resources.profile_share_import_title
import nuvio.composeapp.generated.resources.profile_share_imported
import nuvio.composeapp.generated.resources.profile_share_include_markers
import nuvio.composeapp.generated.resources.profile_share_qr_hint
import nuvio.composeapp.generated.resources.profile_share_too_large
import org.jetbrains.compose.resources.stringResource

/** Draws [text] as a QR code on a white card, with the quiet zone the scanners need. */
@Composable
internal fun QrCodeImage(text: String, modifier: Modifier = Modifier) {
    val qr = remember(text) { QrCode.encodeText(text) } ?: return
    val quiet = 4
    val count = qr.size + quiet * 2
    Canvas(modifier = modifier.aspectRatio(1f).background(Color.White)) {
        val cell = size.width / count
        for (y in 0 until qr.size) for (x in 0 until qr.size) {
            if (qr[x, y]) {
                drawRect(
                    color = Color.Black,
                    topLeft = Offset((x + quiet) * cell, (y + quiet) * cell),
                    // A hair over a cell, so no seams show between neighbouring modules.
                    size = Size(cell + 0.5f, cell + 0.5f),
                )
            }
        }
    }
}

/** The QR code that shares [profile]; the other phone's camera opens the app on it. */
@Composable
internal fun ProfileQrContent(profile: DownloadProfile, purpose: ProfileShare.Purpose) {
    val format by DownloadProfilesRepository.format.collectAsStateWithLifecycle()
    val hasMarkers = format.markers.isNotEmpty()
    var includeMarkers by remember { mutableStateOf(true) }
    val link = remember(profile, includeMarkers, format.markers) {
        ProfileShare.buildLink(profile, includeMarkers && hasMarkers, purpose)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (hasMarkers) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.profile_share_include_markers),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = includeMarkers, onCheckedChange = { includeMarkers = it })
            }
        }
        if (link == null) {
            Text(
                text = stringResource(Res.string.profile_share_too_large),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else {
            QrCodeImage(link, Modifier.widthIn(max = 280.dp).fillMaxWidth())
            Text(
                text = stringResource(Res.string.profile_share_qr_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Asks before saving a profile that arrived through a link. */
@Composable
fun ProfileShareImportDialog() {
    val pending by ProfileShare.pending.collectAsStateWithLifecycle()
    val shared = pending ?: return
    val importedTemplate = stringResource(Res.string.profile_share_imported, "%s")
    AlertDialog(
        onDismissRequest = ProfileShare::dismiss,
        title = { Text(stringResource(Res.string.profile_share_import_title)) },
        text = {
            val purposeText = stringResource(
                if (shared.purpose == ProfileShare.Purpose.AutoPlay) Res.string.profile_share_for_autoplay
                else Res.string.profile_share_for_download,
            )
            Text(
                purposeText + "\n\n" + stringResource(
                    Res.string.profile_share_import_message,
                    shared.profile.name,
                    shared.profile.rules.size,
                    shared.profile.exclusions.size,
                    shared.markerCount,
                ),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val saved = ProfileShare.accept()
                    if (saved != null) NuvioToastController.show(importedTemplate.replace("%s", saved.name))
                },
            ) { Text(stringResource(Res.string.downloads_dialog_import)) }
        },
        dismissButton = {
            TextButton(onClick = ProfileShare::dismiss) { Text(stringResource(Res.string.downloads_dialog_cancel)) }
        },
    )
}
