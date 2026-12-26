package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProgressSaveThrottleTest {
    private val throttle = ProgressSaveThrottle(intervalMs = 10_000L)

    @Test
    fun firstReportIsSaved() {
        assertTrue(throttle.isDue(0L))
        assertTrue(throttle.isDue(1_000_000L))
    }

    @Test
    fun reportsInsideTheIntervalAreNotSaved() {
        throttle.onSaved(1_000_000L)
        assertFalse(throttle.isDue(1_000_000L))
        assertFalse(throttle.isDue(1_009_999L))
    }

    @Test
    fun reportsAreSavedAgainOnceTheIntervalHasPassed() {
        throttle.onSaved(1_000_000L)
        assertTrue(throttle.isDue(1_010_000L))
        assertTrue(throttle.isDue(1_500_000L))
    }

    @Test
    fun everySaveStartsTheIntervalAgain() {
        throttle.onSaved(1_000_000L)
        throttle.onSaved(1_008_000L)
        assertFalse(throttle.isDue(1_010_000L))
        assertTrue(throttle.isDue(1_018_000L))
    }

    @Test
    fun clockGoingBackwardsDoesNotStopSaving() {
        throttle.onSaved(1_000_000L)
        assertTrue(throttle.isDue(999_999L))
        throttle.onSaved(500_000L)
        assertFalse(throttle.isDue(505_000L))
        assertTrue(throttle.isDue(510_000L))
    }
}
