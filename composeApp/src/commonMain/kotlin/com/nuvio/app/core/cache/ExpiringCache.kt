package com.nuvio.app.core.cache

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.Clock

/** A thread-safe cache whose entries run out after a time, and which drops the least recently used ones when full. */
internal class ExpiringCache<K : Any, V : Any>(
    private val maxEntries: Int,
    private val ttlMs: Long,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private class Entry<V>(val value: V, val expiresAtMs: Long)

    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<K, Entry<V>>()

    operator fun get(key: K): V? = synchronized(lock) {
        val entry = entries.remove(key) ?: return@synchronized null
        if (entry.expiresAtMs <= now()) return@synchronized null
        entries[key] = entry
        entry.value
    }

    operator fun set(key: K, value: V) = put(key, value, ttlMs)

    fun put(key: K, value: V, ttlMs: Long) = synchronized(lock) {
        entries.remove(key)
        entries[key] = Entry(value, now() + ttlMs)
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }

    /** Changes a stored value without making it last longer. */
    fun update(key: K, change: (V) -> V) = synchronized(lock) {
        val entry = entries[key] ?: return@synchronized
        entries[key] = Entry(change(entry.value), entry.expiresAtMs)
    }

    fun firstOrNull(predicate: (K, V) -> Boolean): V? = synchronized(lock) {
        val time = now()
        entries.entries.firstOrNull { it.value.expiresAtMs > time && predicate(it.key, it.value.value) }?.value?.value
    }

    fun clear() = synchronized(lock) { entries.clear() }
}
