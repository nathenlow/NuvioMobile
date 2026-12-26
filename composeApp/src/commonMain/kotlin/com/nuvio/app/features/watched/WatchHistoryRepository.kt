package com.nuvio.app.features.watched

import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

private const val POSTER_LOOKUPS_AT_ONCE = 6

/** The posters the library's History view looks up, the newest of them kept on disk. */
object WatchHistoryRepository {
    private val artworkJson = Json { ignoreUnknownKeys = true }
    private var artworkProfileId: Int? = null
    private var lastSavedArtwork: String? = null

    /** What is kept on disk for one title: just enough to draw its poster card before any lookup. */
    @Serializable
    private data class CachedArtwork(
        val type: String,
        val id: String,
        val name: String,
        val poster: String? = null,
        val releaseInfo: String? = null,
    )

    private val posterLookups = Semaphore(POSTER_LOOKUPS_AT_ONCE)
    private val _artwork = MutableStateFlow<Map<String, MetaPreview>>(emptyMap())
    /** Posters and details looked up for history titles, keyed "type:id". The server stores no artwork. */
    val artwork: StateFlow<Map<String, MetaPreview>> = _artwork.asStateFlow()

    /**
     * Brings back the posters kept on disk for the active profile, so the history draws at once and
     * the lookups only run for titles that were not kept. Safe to call often.
     */
    fun loadCachedArtwork() {
        val profileId = ProfileRepository.activeProfileId
        if (artworkProfileId == profileId) return
        artworkProfileId = profileId
        lastSavedArtwork = null
        val stored = WatchHistoryArtworkStorage.load(profileId) ?: return
        val kept = runCatching { artworkJson.decodeFromString<List<CachedArtwork>>(stored) }.getOrNull() ?: return
        lastSavedArtwork = stored
        // A poster looked up in this session is newer than the one on disk.
        _artwork.value = kept.associate {
            "${it.type}:${it.id}" to MetaPreview(id = it.id, type = it.type, name = it.name, poster = it.poster, releaseInfo = it.releaseInfo)
        } + _artwork.value
    }

    /**
     * Keeps on disk the posters of [recent] titles (type, id), the newest first, and nothing else: a
     * title that falls out of the recent ones, or leaves the history, is dropped from the cache.
     */
    fun persistRecentArtwork(recent: List<Pair<String, String>>) {
        loadCachedArtwork()
        val artwork = _artwork.value
        val kept = recent.mapNotNull { (type, id) ->
            artwork["$type:$id"]?.takeUnless { it.poster.isNullOrBlank() }
        }.map { CachedArtwork(it.type, it.id, it.name, it.poster, it.releaseInfo) }
        val profileId = ProfileRepository.activeProfileId
        if (kept.isEmpty()) {
            if (lastSavedArtwork != null) WatchHistoryArtworkStorage.remove(profileId)
            lastSavedArtwork = null
            return
        }
        val payload = artworkJson.encodeToString(kept)
        if (payload == lastSavedArtwork) return
        lastSavedArtwork = payload
        WatchHistoryArtworkStorage.save(profileId, payload)
    }

    /** Forgets every saved poster, when the account's local data is wiped. */
    fun clearLocalState() {
        for (profileId in 1..MAX_PROFILES) WatchHistoryArtworkStorage.remove(profileId)
        artworkProfileId = null
        lastSavedArtwork = null
        _artwork.value = emptyMap()
    }

    /** Looks up artwork for [titles] (type, id, name) not seen before, a few at a time. */
    suspend fun resolveArtwork(titles: List<Triple<String, String, String>>) {
        resolvePreviews(titles.map { (type, id, name) -> WatchedItem(id = id, type = type, name = name, markedAtEpochMs = 0L) })
    }

    /** Looks up artwork for titles not seen before; returns whether anything new was found. */
    private suspend fun resolvePreviews(shown: List<WatchedItem>): Boolean {
        val missing = shown.filter { it.cacheKey() !in _artwork.value }
        if (missing.isEmpty()) return false
        // The server stores no artwork, so look each new title up once, a few at a time.
        val found = coroutineScope {
            missing.map { item ->
                async { posterLookups.withPermit { MetaDetailsRepository.fetch(item.type, item.id)?.let { item to it } } }
            }.awaitAll()
        }.filterNotNull()
        _artwork.value = _artwork.value + found.associate { (item, meta) ->
            item.cacheKey() to MetaPreview(
                id = item.id,
                type = item.type,
                name = meta.name.ifBlank { item.name },
                poster = meta.poster,
                releaseInfo = meta.releaseInfo,
            )
        }
        return found.isNotEmpty()
    }

    private fun WatchedItem.cacheKey() = "$type:$id"
}
