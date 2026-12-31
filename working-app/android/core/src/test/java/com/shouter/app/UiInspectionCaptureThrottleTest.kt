package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiInspectionCaptureThrottleTest {
    @Test fun preservesOneSecondThrottleBoundary() {
        val timestamps = mutableMapOf<String, Long>()

        assertTrue(UiInspectionCaptureThrottle.shouldCapture(timestamps, "pkg:1", 1_000L, false))
        assertFalse(UiInspectionCaptureThrottle.shouldCapture(timestamps, "pkg:1", 1_999L, false))
        assertEquals(1_000L, timestamps["pkg:1"])
        assertTrue(UiInspectionCaptureThrottle.shouldCapture(timestamps, "pkg:1", 2_000L, false))
        assertEquals(2_000L, timestamps["pkg:1"])
    }

    @Test fun forceBypassesThrottleAndRefreshesTimestamp() {
        val timestamps = mutableMapOf("pkg:1" to 1_000L)

        assertTrue(UiInspectionCaptureThrottle.shouldCapture(timestamps, "pkg:1", 1_500L, true))
        assertEquals(1_500L, timestamps["pkg:1"])
        assertFalse(UiInspectionCaptureThrottle.shouldCapture(timestamps, "pkg:1", 2_499L, false))
        assertTrue(UiInspectionCaptureThrottle.shouldCapture(timestamps, "pkg:1", 2_500L, false))
    }

    @Test fun prunesOnlyEntriesAtLeastTenSecondsOld() {
        val timestamps = mutableMapOf(
            "expired" to 1_000L,
            "fresh" to 1_001L,
            "other-package" to 9_500L
        )

        assertTrue(UiInspectionCaptureThrottle.shouldCapture(timestamps, "current" , 11_000L, false))

        assertFalse(timestamps.containsKey("expired"))
        assertEquals(1_001L, timestamps["fresh"])
        assertEquals(9_500L, timestamps["other-package"])
        assertEquals(11_000L, timestamps["current"])
    }

    @Test fun staleWindowKeyCanBeReusedWithoutChangingThrottleSemantics() {
        val timestamps = mutableMapOf("pkg:42" to 1_000L)

        assertTrue(UiInspectionCaptureThrottle.shouldCapture(timestamps, "pkg:42", 11_000L, false))
        assertEquals(11_000L, timestamps["pkg:42"])
        assertEquals(1, timestamps.size)
    }

    @Test fun cardinalityPlateausAtRecentlyActiveWindowKeys() {
        val timestamps = mutableMapOf<String, Long>()
        repeat(100) { index ->
            val now = 1_000L + index * 1_000L
            assertTrue(
                UiInspectionCaptureThrottle.shouldCapture(
                    timestamps,
                    "package:${index}",
                    now,
                    false
                )
            )
        }

        assertEquals(10, timestamps.size)
    }
}
