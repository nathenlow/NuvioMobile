package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watched.watchedItemKey
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Keeps watched marks that did not reach Trakt, and sends them again after a later sync. */
internal object TraktHistoryOutbox {
    @Serializable
    data class Write(
        val item: WatchedItem,
        val remove: Boolean,
        val queuedAtEpochMs: Long,
        val attempts: Int = 0,
    ) {
        val key: String get() = watchedItemKey(item.type, item.id, item.season, item.episode)
    }

    @Serializable
    private data class Stored(val account: String? = null, val writes: List<Write> = emptyList())

    private val log = Logger.withTag("TraktOutbox")
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = SynchronizedObject()
    private val sending = Mutex()
    private var lastAttemptEpochMs = 0L

    internal var load: (Int) -> String? = TraktSyncStorage::loadPendingWrites
    internal var save: (Int, String) -> Unit = TraktSyncStorage::savePendingWrites
    internal var accountKey: (Int) -> String? = TraktAuthRepository::accountKey
    internal var now: () -> Long = TraktPlatformClock::nowEpochMs

    fun queue(profileId: Int, items: Collection<WatchedItem>, remove: Boolean) {
        if (items.isEmpty()) return
        val writes = items.map { Write(item = it, remove = remove, queuedAtEpochMs = now()) }
        val keys = writes.mapTo(hashSetOf()) { it.key }
        update(profileId) { pending -> pending.filterNot { it.key in keys } + writes }
        log.i { "Keeping ${writes.size} watched changes to send to Trakt later" }
    }

    /** A newer change of these items is on its way, so older ones must not follow it. */
    fun discard(profileId: Int, items: Collection<WatchedItem>) {
        if (items.isEmpty()) return
        val keys = items.mapTo(hashSetOf()) { watchedItemKey(it.type, it.id, it.season, it.episode) }
        update(profileId) { pending -> pending.filterNot { it.key in keys } }
    }

    fun clear(profileId: Int) = synchronized(lock) { save(profileId, "") }

    fun pending(profileId: Int): List<Write> = synchronized(lock) { stored(profileId).writes }

    suspend fun sendPending(profileId: Int) {
        if (profileId != ProfileRepository.activeProfileId || pending(profileId).isEmpty()) return
        val attemptAt = now()
        if (attemptAt - lastAttemptEpochMs in 0 until RETRY_INTERVAL_MS || !sending.tryLock()) return
        try {
            lastAttemptEpochMs = attemptAt
            for (remove in listOf(false, true)) {
                val writes = pending(profileId).filter { it.remove == remove }
                if (writes.isEmpty()) continue
                val failed = TraktHistoryService.sendAgain(profileId, writes.map(Write::item), remove).toSet()
                update(profileId) { pending ->
                    pending.mapNotNull { write ->
                        when {
                            write !in writes -> write
                            write.item !in failed -> null
                            write.attempts + 1 >= MAX_ATTEMPTS -> null
                            attemptAt - write.queuedAtEpochMs > MAX_AGE_MS -> null
                            else -> write.copy(attempts = write.attempts + 1)
                        }
                    }
                }
            }
        } finally {
            sending.unlock()
        }
    }

    private fun update(profileId: Int, change: (List<Write>) -> List<Write>) = synchronized(lock) {
        val current = stored(profileId).writes
        val updated = change(current).takeLast(MAX_WRITES)
        if (updated == current) return@synchronized
        save(profileId, if (updated.isEmpty()) "" else json.encodeToString(Stored(accountKey(profileId), updated)))
    }

    /** What is kept for another Trakt account than the connected one does not count. */
    private fun stored(profileId: Int): Stored =
        load(profileId)
            ?.takeIf(String::isNotBlank)
            ?.let { runCatching { json.decodeFromString<Stored>(it) }.getOrNull() }
            ?.takeIf { it.account == accountKey(profileId) }
            ?: Stored()

    private const val RETRY_INTERVAL_MS = 60_000L
    private const val MAX_ATTEMPTS = 20
    private const val MAX_WRITES = 2_000
    private const val MAX_AGE_MS = 30L * 24L * 60L * 60L * 1_000L
}
