package com.nuvio.app.features.collection

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.DocumentSyncMarker
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object CollectionSyncService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("CollectionSyncService")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private const val PUSH_DEBOUNCE_MS = 1500L
    private val PUSH_RETRY_DELAYS_MS = listOf(15_000L, 60_000L, 300_000L)

    private var observeJob: Job? = null
    private val documentMutex = Mutex()

    fun startObserving() {
        if (observeJob?.isActive == true) return
        observeLocalChangesAndPush()
    }

    suspend fun pullFromServer(profileId: Int) {
        if (ProfileRepository.activeProfileId != profileId) return
        val userId = signedInUserId() ?: return
        try {
            documentMutex.withLock { pull(profileId, userId) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.e(error) { "pullFromServer — FAILED" }
        }
    }

    private suspend fun pull(profileId: Int, userId: String) {
        val params = buildJsonObject {
            put("p_profile_id", profileId)
        }
        val result = SupabaseProvider.client.postgrest.rpc("sync_pull_collections", params)
        val blob = result.decodeList<SupabaseCollectionBlob>().firstOrNull()
        if (ProfileRepository.activeProfileId != profileId) return
        val marker = marker(profileId)

        // Changes the server never got win over the copy they were made from.
        if (blob == null || (marker.unsent && marker.syncedUserId == userId)) {
            log.i { "pullFromServer — keeping the local collections, unsent=${marker.unsent}" }
            saveMarker(profileId, marker.copy(syncedUserId = userId))
            if (marker.unsent) push(profileId, userId)
            return
        }

        val remoteCollectionsJson = if (blob.collectionsJson == JsonNull) {
            JsonArray(emptyList())
        } else {
            blob.collectionsJson
        }
        val remoteJson = remoteCollectionsJson.toString()
        val remoteCollections = runCatching { json.decodeFromString<List<Collection>>(remoteJson) }.getOrNull()
        if (remoteCollections == null) {
            log.w { "pullFromServer — failed to parse remote collections JSON" }
            return
        }

        if (marker.unsent) {
            // Made before this device ever saw the account's collections: keep both.
            CollectionRepository.mergeFromRemote(remoteCollections, remoteCollectionsJson)
            saveMarker(profileId, DocumentSyncMarker(syncedUserId = userId, unsent = true))
            push(profileId, userId)
            return
        }

        if (remoteJson != CollectionRepository.exportToJson()) {
            CollectionRepository.applyFromRemote(remoteCollections, remoteCollectionsJson)
            log.i { "pullFromServer — applied ${remoteCollections.size} collections from remote" }
        }
        saveMarker(profileId, DocumentSyncMarker(syncedUserId = userId))
    }

    /** Sends what is stored for [profileId], which need not be the active one any more. */
    private suspend fun push(profileId: Int, userId: String) {
        val payload = CollectionStorage.loadPayload(profileId) ?: "[]"
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_collections_json", json.parseToJsonElement(payload))
            putSyncOriginClientId()
        }
        SupabaseProvider.client.postgrest.rpc("sync_push_collections", params)
        val changedMeanwhile = (CollectionStorage.loadPayload(profileId) ?: "[]") != payload
        saveMarker(profileId, DocumentSyncMarker(syncedUserId = userId, unsent = changedMeanwhile))
        log.d { "push — success" }
    }

    /** False when it has to be tried again. */
    private suspend fun sendChanges(profileId: Int): Boolean {
        val userId = signedInUserId() ?: return true
        return try {
            documentMutex.withLock {
                val marker = marker(profileId)
                when {
                    !marker.unsent -> Unit
                    marker.syncedUserId == userId -> push(profileId, userId)
                    ProfileRepository.activeProfileId == profileId -> pull(profileId, userId)
                }
            }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.e(error) { "sendChanges — FAILED" }
            false
        }
    }

    @OptIn(FlowPreview::class)
    private fun observeLocalChangesAndPush() {
        val changedProfiles = MutableStateFlow(emptySet<Int>())
        observeJob = scope.launch {
            launch {
                CollectionRepository.localChangeEvents.collect { profileId -> changedProfiles.update { it + profileId } }
            }
            CollectionRepository.localChangeEvents
                .debounce(PUSH_DEBOUNCE_MS)
                .collectLatest {
                    for (retryDelayMs in listOf(0L) + PUSH_RETRY_DELAYS_MS) {
                        delay(retryDelayMs)
                        changedProfiles.value.forEach { profileId ->
                            if (sendChanges(profileId)) changedProfiles.update { it - profileId }
                        }
                        if (changedProfiles.value.isEmpty()) break
                    }
                }
        }
    }

    internal fun noteLocalChange(profileId: Int) {
        saveMarker(profileId, marker(profileId).copy(unsent = true))
    }

    /** An import takes the place of the account's collections too, also when this device never saw those. */
    internal fun noteReplaced(profileId: Int) {
        val marker = marker(profileId)
        saveMarker(profileId, marker.copy(syncedUserId = signedInUserId() ?: marker.syncedUserId, unsent = true))
    }

    private fun marker(profileId: Int) = DocumentSyncMarker.decode(CollectionStorage.loadSyncMarker(profileId))

    private fun saveMarker(profileId: Int, marker: DocumentSyncMarker) =
        CollectionStorage.saveSyncMarker(profileId, marker.encode())

    private fun signedInUserId(): String? =
        (AuthRepository.state.value as? AuthState.Authenticated)?.takeUnless { it.isAnonymous }?.userId
}
