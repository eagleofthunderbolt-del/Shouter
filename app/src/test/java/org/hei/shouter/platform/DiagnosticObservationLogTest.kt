package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticObservationLogTest {
    @Test
    fun retainsOnlyLatestFiveHundredRecognitionResults() {
        DiagnosticObserverStatus.clearHistory()
        repeat(600) { index ->
            DiagnosticObserverStatus.recordObservation(
                "com.openai.chatgpt", 2048, 2, index.toLong(), "NO_COMMAND"
            )
        }

        val observations = DiagnosticObserverStatus.observationsSnapshot()
        assertEquals(500, observations.size)
        assertEquals("com.openai.chatgpt", observations.first().packageName)
        assertEquals(100L, observations.first().observedAtMillis)
        assertEquals(599L, observations.last().observedAtMillis)
        assertEquals("NO_COMMAND", observations.last().outcome)
        DiagnosticObserverStatus.clearHistory()
    }

    @Test
    fun clearHistoryErasesRecognitionHistory() {
        DiagnosticObserverStatus.recordObservation(
            "com.android.chrome", 2048, 2, 1L, "NO_COMMAND"
        )
        DiagnosticObserverStatus.clearHistory()

        assertTrue(DiagnosticObserverStatus.observationsSnapshot().isEmpty())
    }
}
