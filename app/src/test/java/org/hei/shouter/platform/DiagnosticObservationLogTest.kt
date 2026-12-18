package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticObservationLogTest {
    @Test
    fun retainsOnlyLatestFiveHundredObservationsIncludingCapturedText() {
        DiagnosticObserverStatus.clearHistory()
        repeat(600) { index ->
            DiagnosticObserverStatus.recordObservation(
                "com.openai.chatgpt", 2048, 2, index.toLong(), "NO_COMMAND", listOf("observed-$index")
            )
        }

        val observations = DiagnosticObserverStatus.observationsSnapshot()
        assertEquals(500, observations.size)
        assertEquals("com.openai.chatgpt", observations.first().packageName)
        assertEquals(100L, observations.first().observedAtMillis)
        assertEquals(599L, observations.last().observedAtMillis)
        assertEquals("NO_COMMAND", observations.last().outcome)
        assertEquals(listOf("observed-100"), observations.first().observedTexts)
        assertEquals(listOf("observed-599"), observations.last().observedTexts)
        DiagnosticObserverStatus.clearHistory()
    }

    @Test
    fun clearHistoryErasesCapturedObservationText() {
        DiagnosticObserverStatus.recordObservation(
            "com.android.chrome", 2048, 2, 1L, "NO_COMMAND", listOf("private diagnostic text")
        )
        DiagnosticObserverStatus.clearHistory()

        assertTrue(DiagnosticObserverStatus.observationsSnapshot().isEmpty())
    }
}
