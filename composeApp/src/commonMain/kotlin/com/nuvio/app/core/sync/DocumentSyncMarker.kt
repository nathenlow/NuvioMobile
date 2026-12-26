package com.nuvio.app.core.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What a profile's document that is synced as a whole, such as its collections, still has to do.
 *
 * @property syncedUserId the account this device last read or wrote the document for
 * @property unsent there are local changes that the server has not accepted yet
 */
@Serializable
internal data class DocumentSyncMarker(
    val syncedUserId: String? = null,
    val unsent: Boolean = false,
) {
    fun encode(): String = Json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(value: String?): DocumentSyncMarker =
            value?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: DocumentSyncMarker()
    }
}
