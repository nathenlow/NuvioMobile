package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProgressThrottleTest {
    private val throttle = ProgressThrottle(intervalMs = 10_000L)

    @Test
    fun firstReportIsDue() {
        assertTrue(throttle.isDue(0L))
        assertTrue(throttle.isDue(1_000_000L))
    }

    @Test
    fun reportsInsideTheIntervalAreNotDue() {
        throttle.restart(1_000_000L)
        assertFalse(throttle.isDue(1_000_000L))
        assertFalse(throttle.isDue(1_009_999L))
    }

    @Test
    fun reportsAreDueAgainOnceTheIntervalHasPassed() {
        throttle.restart(1_000_000L)
        assertTrue(throttle.isDue(1_010_000L))
        assertTrue(throttle.isDue(1_500_000L))
    }

    @Test
    fun everyRestartStartsTheIntervalAgain() {
        throttle.restart(1_000_000L)
        throttle.restart(1_008_000L)
        assertFalse(throttle.isDue(1_010_000L))
        assertTrue(throttle.isDue(1_018_000L))
    }

    @Test
    fun clockGoingBackwardsDoesNotHoldReportsBack() {
        throttle.restart(1_000_000L)
        assertTrue(throttle.isDue(999_999L))
        throttle.restart(500_000L)
        assertFalse(throttle.isDue(505_000L))
        assertTrue(throttle.isDue(510_000L))
    }
}
