package com.nuvio.app.features.plugins.runtime

import com.nuvio.app.features.plugins.runtime.host.PluginSleeps
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class PluginSleepsTest {
    @Test
    fun aClearedTimerEndsItsWait() = runTest {
        val sleeps = PluginSleeps()
        val waiting = launch { sleeps.sleep(1L, 60_000L) }
        runCurrent()
        sleeps.cancel(1L)
        waiting.join()
        sleeps.cancel(2L)
        sleeps.sleep(2L, 60_000L)
        assertEquals(0L, currentTime)
        sleeps.sleep(3L, 50L)
        assertEquals(50L, currentTime)
    }
}
