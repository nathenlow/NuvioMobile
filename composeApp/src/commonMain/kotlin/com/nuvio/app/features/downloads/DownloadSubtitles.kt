package com.nuvio.app.features.downloads

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.player.PlayerSubtitleCueParser
import com.nuvio.app.features.player.loadAddonSubtitles
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal object DownloadSubtitles {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun prepare(item: DownloadItem, localVideoUri: String): Unit = withContext(Dispatchers.Default) {
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        val saved = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }.toMutableList()
        if (manifest.complete && saved.size == manifest.tracks.size) return@withContext
        var nextFileIndex = (saved.maxOfOrNull { it.fileName.substringBefore('.').toIntOrNull() ?: -1 } ?: -1) + 1
        val addonSubtitles = loadAddonSubtitles(item.subtitleRequests).map {
            StreamSubtitle(url = it.url, language = it.language, name = it.display)
        }
        val pending = (item.sourceSubtitles + addonSubtitles)
            .distinctBy { it.url }
            .filter { subtitle ->
                (subtitle.url.startsWith("https://", true) || subtitle.url.startsWith("http://", true)) &&
                    saved.none { it.sourceUrl == subtitle.url }
            }
        for (batch in pending.chunked(4)) {
            val fetched = coroutineScope {
                batch.map { subtitle ->
                    async {
                        val body = try {
                            withTimeoutOrNull(15_000L) {
                                httpGetTextWithHeaders(subtitle.url, subtitle.headers.orEmpty())
                            }?.takeIf { it.isNotBlank() && PlayerSubtitleCueParser.parse(it, subtitle.url).isNotEmpty() }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            null
                        }
                        subtitle to body
                    }
                }.awaitAll()
            }
            for ((subtitle, body) in fetched) {
                currentCoroutineContext().ensureActive()
                if (body == null) continue
                val extension = PlayerSubtitleCueParser.fileExtension(body, subtitle.url)
                val fileName = "${nextFileIndex++}.$extension"
                try {
                    storage.write(fileName, body)
                    saved += DownloadedSubtitle(
                        sourceUrl = subtitle.url,
                        fileName = fileName,
                        language = subtitle.language,
                        name = subtitle.name,
                        fromAddon = item.sourceSubtitles.none { it.url == subtitle.url },
                    )
                    storage.write("manifest.json", json.encodeToString(SubtitleManifest(tracks = saved.toList())))
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                }
            }
        }
        currentCoroutineContext().ensureActive()
        // Complete once the addons answered (or after a few tries); a failed fetch is retried on play.
        val attempts = manifest.attempts + 1
        val complete = item.subtitleRequests.isEmpty() || addonSubtitles.isNotEmpty() || attempts >= MAX_SUBTITLE_ATTEMPTS
        runCatching {
            storage.write("manifest.json", json.encodeToString(SubtitleManifest(complete = complete, attempts = attempts, tracks = saved)))
        }
        Unit
    }

    private val retryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val retrying = mutableSetOf<String>()

    /**
     * A download whose subtitle fetch failed (an addon timed out) is tried again when it is played, so
     * the next play has them. Runs in the background and at most once at a time per download.
     */
    fun retryIfIncomplete(item: DownloadItem, localVideoUri: String) {
        if (!localVideoUri.startsWith("file:")) return
        if (readManifest(DownloadSubtitleStorage(localVideoUri)).complete) return
        if (!retrying.add(localVideoUri)) return
        retryScope.launch {
            try {
                runCatching { prepare(item, localVideoUri) }
            } finally {
                retrying.remove(localVideoUri)
            }
        }
    }

    fun localSubtitles(localVideoUri: String): List<StreamSubtitle> {
        if (!localVideoUri.hasSideFiles()) return emptyList()
        val storage = DownloadSubtitleStorage(localVideoUri)
        return readManifest(storage).tracks.mapNotNull { track ->
            val uri = storage.localFileUri(track.fileName) ?: return@mapNotNull null
            StreamSubtitle(url = uri, language = track.language, name = track.name, fromAddon = track.fromAddon, sourceUrl = track.sourceUrl)
        }
    }

    /** The saved manifest without the addresses the subtitles came from, which can carry account keys. */
    fun manifestWithoutAddresses(text: String): String? =
        runCatching { json.decodeFromString<SubtitleManifest>(text) }.getOrNull()?.let { manifest ->
            json.encodeToString(manifest.copy(tracks = manifest.tracks.map { it.copy(sourceUrl = "saved:${it.fileName}") }))
        }

    private fun readManifest(storage: DownloadSubtitleStorage): SubtitleManifest =
        runCatching {
            storage.read("manifest.json")?.let { json.decodeFromString<SubtitleManifest>(it) }
        }.getOrNull() ?: SubtitleManifest()
}

private const val MAX_SUBTITLE_ATTEMPTS = 3

@Serializable
private data class SubtitleManifest(
    val complete: Boolean = false,
    val attempts: Int = 0,
    val tracks: List<DownloadedSubtitle> = emptyList(),
)

@Serializable
private data class DownloadedSubtitle(
    val sourceUrl: String,
    val fileName: String,
    val language: String,
    val name: String? = null,
    /** Fetched from an add-on, not supplied by the stream. Downloads saved before this was recorded count as add-on. */
    val fromAddon: Boolean = true,
)

internal expect class DownloadSubtitleStorage(localVideoUri: String) {
    fun read(fileName: String): String?
    fun write(fileName: String, text: String)
    fun localFileUri(fileName: String): String?
    fun remove()
}
