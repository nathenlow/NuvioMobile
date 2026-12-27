package com.nuvio.app.features.settings

import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.downloads.DownloadsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_verify_clean
import nuvio.composeapp.generated.resources.downloads_verify_result
import nuvio.composeapp.generated.resources.downloads_verify_unavailable
import nuvio.composeapp.generated.resources.downloads_verify_unmatched
import org.jetbrains.compose.resources.getString

/** "Check downloads against files". It goes on, and reports, after the settings page is left. */
internal object DownloadsVerification {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    fun start() {
        if (!_running.compareAndSet(expect = false, update = true)) return
        scope.launch {
            val result = try {
                DownloadsRepository.verifyAgainstDisk()
            } finally {
                _running.value = false
            }
            val notes = buildList {
                add(
                    if (result.changedAnything) {
                        getString(
                            Res.string.downloads_verify_result,
                            result.removedRecords,
                            result.restoredRecords,
                            result.cleanedLeftovers,
                        )
                    } else {
                        getString(Res.string.downloads_verify_clean)
                    },
                )
                if (result.unmatchedFiles > 0) add(getString(Res.string.downloads_verify_unmatched, result.unmatchedFiles))
                if (result.unavailableFiles > 0) {
                    add(getString(Res.string.downloads_verify_unavailable, result.unavailableFiles))
                }
            }
            NuvioToastController.show(notes.joinToString("\n"))
        }
    }
}
