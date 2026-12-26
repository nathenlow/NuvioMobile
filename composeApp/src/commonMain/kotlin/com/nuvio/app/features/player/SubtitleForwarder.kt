package com.nuvio.app.features.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

object SubtitleForwarder {

    /**
     * Fetches addon subtitles for the given content and keeps those in one of [languageTargets],
     * best language first. An addon that hasn't answered after [timeoutMs] is left out; the
     * subtitles of the others are still used.
     *
     * Note: this path does **not** trigger lazy hash computation. The caller passes
     * whatever extras are already available (from [StreamBehaviorHints]). Computing
     * the hash would add latency that is unacceptable for the external-player launch
     * flow, which is already bounded by [timeoutMs].
     */
    suspend fun fetchForExternalPlayer(
        type: String,
        videoId: String,
        languageTargets: List<String>,
        extras: SubtitleRequestExtras? = null,
        timeoutMs: Long = 10_000L,
    ): List<SubtitleInput>? {
        return try {
            SubtitleRepository.fetchAddonSubtitles(type, videoId, extras)

            // Give the internal coroutine a chance to start and set isLoading = true
            delay(50)
            withTimeoutOrNull(timeoutMs) {
                SubtitleRepository.isLoading.first { !it }
            }

            SubtitleRepository.addonSubtitles.value
                .inPreferredLanguages(languageTargets) { it.language }
                .map { subtitle ->
                    SubtitleInput(
                        url = subtitle.url,
                        name = subtitle.display,
                        lang = subtitle.language,
                    )
                }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

/** The items in one of [targets], those in the most wanted language first. */
internal fun <T> List<T>.inPreferredLanguages(targets: List<String>, language: (T) -> String?): List<T> =
    mapNotNull { item ->
        targets.indexOfFirst { languageMatchesPreference(language(item), it) }
            .takeIf { it >= 0 }
            ?.let { it to item }
    }.sortedBy { it.first }.map { it.second }
