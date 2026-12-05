package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamSubtitle

internal fun String.isLocalSubtitleUri(): Boolean {
    val trimmed = trim()
    val scheme = trimmed.substringBefore(':', missingDelimiterValue = "")
        .lowercase()
    return when {
        scheme == "file" || scheme == "content" || scheme == "android.resource" -> true
        ':' !in trimmed && trimmed.startsWith("/") -> true
        else -> false
    }
}

internal fun StreamSubtitle.toAddonSubtitle(): AddonSubtitle = AddonSubtitle(
    id = url,
    url = url,
    language = normalizeLanguageCode(language) ?: language,
    display = name?.takeIf { it.isNotBlank() } ?: language,
    addonName = name,
)

internal fun mergeStreamAndAddonSubtitles(
    addonSubtitles: List<AddonSubtitle>,
    streamSubtitles: List<StreamSubtitle>,
): List<AddonSubtitle> {
    // A download's own subtitle files are player tracks, but the ones it saved from add-ons are listed
    // with the add-ons', so choosing one lets AutoSync line it up.
    val remoteStreamSubtitles = streamSubtitles.filter { !it.url.isLocalSubtitleUri() || it.fromAddon }
    if (remoteStreamSubtitles.isEmpty()) return addonSubtitles
    // A download plays with its saved add-on subtitles and the add-ons' live results; a live result that
    // was saved is the saved one.
    val savedSources = remoteStreamSubtitles.mapNotNull { it.sourceUrl }.toSet()
    val liveOnly = addonSubtitles.filterNot { it.url in savedSources }
    return (remoteStreamSubtitles.map { it.toAddonSubtitle() } + liveOnly)
        .distinctBy { "${it.id}|${it.url}" }
}
