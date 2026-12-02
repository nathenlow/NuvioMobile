package com.nuvio.app.features.downloads

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Shares a profile (and the markers its conditions rely on) as a `nuvio://profile?d=...` link, which
 * fits in a QR code. Scanning it with the phone's camera opens the app and asks to import it.
 */
object ProfileShare {
    /** What the shared profile is for on the phone that shares it. */
    enum class Purpose(internal val code: String) {
        Download("download"),
        AutoPlay("autoplay"),
    }

    @Serializable
    internal data class Payload(
        val p: DownloadProfile,
        val m: List<StreamMarker> = emptyList(),
        /** [Purpose.code]; empty for a link made before this existed (treated as a download profile). */
        val u: String = "",
    )

    /** A link that carries the profile; the addon's templates are left out, only the markers go. */
    class Shared internal constructor(internal val payload: Payload) {
        val profile: DownloadProfile get() = payload.p
        val markerCount: Int get() = payload.m.size
        val purpose: Purpose get() = Purpose.entries.firstOrNull { it.code == payload.u } ?: Purpose.Download
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; isLenient = true }

    // What a QR code holds at its largest, with some room left for the "nuvio://profile?d=" part.
    const val MAX_LINK_LENGTH = 2900

    @OptIn(ExperimentalEncodingApi::class)
    fun buildLink(profile: DownloadProfile, includeMarkers: Boolean, purpose: Purpose): String? {
        val markers = if (includeMarkers) DownloadProfilesRepository.markers() else emptyList()
        val payload = Payload(profile.copy(builtIn = false), markers, purpose.code)
        val data = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            .encode(json.encodeToString(payload).encodeToByteArray())
        return "nuvio://profile?d=$data".takeIf { it.length <= MAX_LINK_LENGTH }
    }

    @OptIn(ExperimentalEncodingApi::class)
    internal fun decode(data: String): Shared? = runCatching {
        val bytes = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(data.trim())
        Shared(json.decodeFromString<Payload>(bytes.decodeToString()))
    }.getOrNull()

    private val _pending = MutableStateFlow<Shared?>(null)
    /** A profile that arrived through a link and waits for the user's yes. */
    val pending: StateFlow<Shared?> = _pending.asStateFlow()

    internal fun offer(data: String): Boolean {
        val shared = decode(data) ?: return false
        _pending.value = shared
        return true
    }

    fun dismiss() {
        _pending.value = null
    }

    /** Saves the pending profile as a new editable one, adds its markers, uses it for its purpose, and returns it. */
    fun accept(): DownloadProfile? {
        val shared = _pending.value ?: return null
        _pending.value = null
        val saved = DownloadProfilesRepository.import(shared.profile.let { json.encodeToString(it) }) ?: return null
        when (shared.purpose) {
            Purpose.AutoPlay -> DownloadProfilesRepository.setAutoPlay(saved.id)
            Purpose.Download -> DownloadProfilesRepository.setActive(saved.id)
        }
        if (shared.payload.m.isNotEmpty()) {
            val format = DownloadProfilesRepository.format.value
            DownloadProfilesRepository.saveFormat(
                format.copy(markers = (format.markers + shared.payload.m).distinct()),
            )
        }
        return saved
    }
}
