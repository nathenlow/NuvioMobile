package com.nuvio.app.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal const val PROVIDER_API_KEY_FIELD = "api_key"
internal const val PROVIDER_CLIENT_ID_FIELD = "client_id"

internal object ProviderCredentialIds {
    const val TMDB = "tmdb"
    const val MDBLIST = "mdblist"
    const val ANIMESKIP = "animeskip"
    const val INTRODB = "introdb"

    fun debrid(providerId: String): String = "debrid:$providerId"
}

internal data class ProviderCredentialValue(
    val provider: String,
    val field: String,
    val value: String,
) {
    fun credentialJson(): JsonObject = buildJsonObject {
        put(field, value.trim())
    }
}

internal data class ProviderCredentialSnapshot(
    val profileId: Int,
    val values: List<ProviderCredentialValue>,
) {
    init {
        require(values.map(ProviderCredentialValue::provider).distinct().size == values.size)
    }

    /** The account's values in place of these; those of the providers in [keep] stay as they are. */
    fun mergeRemote(
        rows: List<SupabaseProviderCredential>,
        keep: Set<String> = emptySet(),
    ): ProviderCredentialSnapshot {
        val remoteByProvider = rows.associateBy { it.provider.lowercase() }
        return copy(
            values = values.map { local ->
                if (local.provider in keep) return@map local
                val remote = remoteByProvider[local.provider.lowercase()] ?: return@map local.copy(value = "")
                val element = remote.credentialJson[local.field] as? JsonPrimitive
                    ?: error("Invalid credential payload for ${local.provider}")
                val value = element.contentOrNull
                    ?: error("Invalid credential value for ${local.provider}")
                local.copy(value = value.trim())
            },
        )
    }
}

/**
 * Which credentials the account does not have yet.
 *
 * @property userId the account this is about
 * @property pulled this device has read the account's credentials, so it knows what it would overwrite
 * @property unsent the providers whose local value is newer than the account's
 */
@Serializable
internal data class CredentialSyncMarker(
    val userId: String? = null,
    val pulled: Boolean = false,
    val unsent: Set<String> = emptySet(),
) {
    fun forUser(userId: String): CredentialSyncMarker =
        if (this.userId == userId) this else CredentialSyncMarker(userId)

    /** The providers in [local] whose value has to survive a download that brought [rows]. */
    fun keptOver(rows: List<SupabaseProviderCredential>, local: ProviderCredentialSnapshot): Set<String> {
        if (pulled) return unsent
        // Entered before this device first read the account: it has no value for them that could be newer.
        val known = rows.map { it.provider.lowercase() }.toSet()
        return unsent + local.values.filter { it.value.isNotBlank() && it.provider.lowercase() !in known }.map { it.provider }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(value: String?): CredentialSyncMarker =
            value?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: CredentialSyncMarker()
    }
}

/** The providers whose value differs between the two. */
internal fun ProviderCredentialSnapshot.changedSince(earlier: ProviderCredentialSnapshot): Set<String> {
    val before = earlier.values.associate { it.provider to it.value }
    return values.filter { before[it.provider] != it.value }.map { it.provider }.toSet()
}

@Serializable
internal data class SupabaseProviderCredential(
    val provider: String,
    @SerialName("credential_json") val credentialJson: JsonObject,
    @SerialName("updated_at") val updatedAt: String? = null,
)
