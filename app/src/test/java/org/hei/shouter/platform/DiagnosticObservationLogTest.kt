package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticObservationLogTest {
    @Test
    fun retainsOnlyLatestOneHundredMetadataOnlyObservations() {
        DiagnosticObserverStatus.clearHistory()
        repeat(120) { index ->
            DiagnosticObserverStatus.recordObservation(
                "com.openai.chatgpt", 2048, 2, index.toLong(), "NO_COMMAND"
            )
        }

        val observations = DiagnosticObserverStatus.observationsSnapshot()
        assertEquals(100, observations.size)
        assertEquals("com.openai.chatgpt", observations.first().packageName)
        assertEquals(20L, observations.first().observedAtMillis)
        assertEquals(119L, observations.last().observedAtMillis)
        assertEquals("NO_COMMAND", observations.last().outcome)
        DiagnosticObserverStatus.clearHistory()
    }

    @Test
    fun clearHistoryErasesObservationMetadata() {
        DiagnosticObserverStatus.recordObservation(
            "com.android.chrome", 2048, 2, 1L, "NO_COMMAND"
        )
        DiagnosticObserverStatus.clearHistory()

        assertTrue(DiagnosticObserverStatus.observationsSnapshot().isEmpty())
    }
}
