package com.nuvio.app.core.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExpiringCacheTest {
    private var clock = 0L
    private val cache = ExpiringCache<String, Int>(maxEntries = 2, ttlMs = 100L, now = { clock })

    @Test
    fun entriesRunOutAndChangingOneDoesNotRenewIt() {
        cache["a"] = 1
        clock = 60L
        cache.update("a") { it + 1 }
        assertEquals(2, cache["a"])
        clock = 100L
        assertNull(cache["a"])
    }

    @Test
    fun theLeastRecentlyUsedEntryIsDroppedFirst() {
        cache["a"] = 1
        cache["b"] = 2
        cache["a"]
        cache["c"] = 3
        assertNull(cache["b"])
        assertEquals(1, cache["a"])
        assertEquals(3, cache["c"])
    }
}
