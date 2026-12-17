package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticObservationLogTest {
    @Test
    fun retainsOnlyLatestOneHundredObservations() {
        DiagnosticObserverStatus.clearHistory()
        repeat(120) { index ->
            DiagnosticObserverStatus.recordObservation(
                "com.openai.chatgpt", 2048, 2, index.toLong(),
                "observation-$index", "NO_COMMAND"
            )
        }

        val observations = DiagnosticObserverStatus.observationsSnapshot()
        assertEquals(100, observations.size)
        assertEquals("observation-20", observations.first().sourceText)
        assertEquals("observation-119", observations.last().sourceText)
        DiagnosticObserverStatus.clearHistory()
    }

    @Test
    fun truncatesLongObservedTextAndMarksIt() {
        DiagnosticObserverStatus.clearHistory()
        DiagnosticObserverStatus.recordObservation(
            "com.android.chrome", 2048, 2, 1L,
            "x".repeat(100_001), "NO_COMMAND"
        )

        val observation = DiagnosticObserverStatus.observationsSnapshot().single()
        assertEquals(100_000, observation.sourceText?.length)
        assertTrue(observation.textTruncated)
        DiagnosticObserverStatus.clearHistory()
    }

    @Test
    fun clearHistoryErasesObservationText() {
        DiagnosticObserverStatus.recordObservation(
            "com.openai.chatgpt", 2048, 2, 1L,
            "private observed text", "NO_COMMAND"
        )
        DiagnosticObserverStatus.clearHistory()

        assertTrue(DiagnosticObserverStatus.observationsSnapshot().isEmpty())
    }
}
