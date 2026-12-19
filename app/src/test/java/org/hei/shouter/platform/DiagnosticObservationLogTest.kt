package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticObservationLogTest {
    @Test
    fun retainsOnlyLatestTwoHundredFiftyRecognitionResults() {
        DiagnosticObserverStatus.clearHistory()
        DiagnosticObserverStatus.configureObservationSettings(cap = 250, delayMillis = 0)
        try {
            repeat(400) { index ->
                DiagnosticObserverStatus.recordObservation(
                    "com.openai.chatgpt", 2048, 2, index.toLong(), "NO_COMMAND"
                )
            }

            val observations = DiagnosticObserverStatus.observationsSnapshot()
            assertEquals(250, observations.size)
            assertEquals("com.openai.chatgpt", observations.first().packageName)
            assertEquals(150L, observations.first().observedAtMillis)
            assertEquals(399L, observations.last().observedAtMillis)
            assertEquals("NO_COMMAND", observations.last().outcome)
        } finally {
            DiagnosticObserverStatus.clearHistory()
            DiagnosticObserverStatus.configureObservationSettings(
                cap = 250,
                delayMillis = ShouterRuntimePreferences.DEFAULT_DIAGNOSTIC_DELAY
            )
        }
    }

    @Test
    fun clearHistoryErasesRecognitionHistory() {
        DiagnosticObserverStatus.recordObservation(
            "com.android.chrome", 2048, 2, 1L, "NO_COMMAND"
        )
        DiagnosticObserverStatus.clearHistory()

        assertTrue(DiagnosticObserverStatus.observationsSnapshot().isEmpty())
    }

    @Test
    fun retainsBoundedTextPreviewAndItsSourceForDiagnosis() {
        DiagnosticObserverStatus.clearHistory()
        DiagnosticObserverStatus.configureObservationSettings(cap = 250, delayMillis = 0)
        try {
            val text = "x".repeat(5000) + "\n//Shouter-NotifyOwner"
            DiagnosticObserverStatus.recordObservation(
                "com.openai.chatgpt", 2048, 0, 10L, "NO_COMMAND",
                observedText = text, textSource = "PERIODIC_SCREEN_TREE"
            )
            val observation = DiagnosticObserverStatus.observationsSnapshot().single()
            assertEquals("PERIODIC_SCREEN_TREE", observation.textSource)
            assertTrue(observation.textPreview!!.contains("//Shouter-NotifyOwner"))
            assertTrue(observation.textPreview!!.startsWith("[...earlier text omitted...]"))
            assertTrue(observation.textPreview!!.length < 4100)
        } finally {
            DiagnosticObserverStatus.clearHistory()
            DiagnosticObserverStatus.configureObservationSettings(cap = 250, delayMillis = ShouterRuntimePreferences.DEFAULT_DIAGNOSTIC_DELAY)
        }
    }
    @Test
    fun failureClassifierKeepsDeliveryFailuresButIgnoresNormalRecognition() {
        assertTrue(isFailureDiagnosticOutcome("COMPOSER_TEXT_NOT_CONFIRMED"))
        assertTrue(isFailureDiagnosticOutcome("SEND_VERIFICATION: draftStillPresent=true"))
        assertTrue(isFailureDiagnosticOutcome("NO_EDITABLE_COMPOSER"))
        assertTrue(isFailureDiagnosticOutcome("DELAYED_COMMAND_EXECUTION: SEND FAILED"))
        assertTrue(!isFailureDiagnosticOutcome("NO_COMMAND"))
        assertTrue(!isFailureDiagnosticOutcome("REJECTED: malformed command"))
    }

}
