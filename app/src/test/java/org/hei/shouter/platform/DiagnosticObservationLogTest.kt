package org.hei.shouter.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticObservationLogTest {
    @Test
    fun defaultObservationCapIsOneHundred() {
        assertEquals(100, ShouterRuntimePreferences.DEFAULT_OBSERVATION_CAP)
    }

    @Test
    fun commandHistoryTracksDistinctRecognitionsAndUpdatesTheSameExecution() {
        DiagnosticObserverStatus.clearHistory()
        DiagnosticObserverStatus.configureObservationSettings(cap = 2, delayMillis = 0)
        try {
            DiagnosticObserverStatus.recordCommandExecution(
                "first-id", "com.openai.chatgpt", "Shouter-ImDeactivating",
                2048, 100L, "RECOGNIZED", 100L
            )
            DiagnosticObserverStatus.recordCommandExecution(
                "first-id", "com.openai.chatgpt", "Shouter-ImDeactivating",
                2048, 100L, "RESULT: SEND_ACTION_DISPATCHED", 250L
            )
            DiagnosticObserverStatus.recordCommandExecution(
                "second-id", "com.android.chrome", "Shouter-NotifyOwner",
                2048, 300L, "RECOGNIZED", 300L
            )
            val records = DiagnosticObserverStatus.commandExecutionsSnapshot()
            assertEquals(2, records.size)
            assertEquals("first-id", records[0].executionId)
            assertEquals("RESULT: SEND_ACTION_DISPATCHED", records[0].status)
            assertEquals(250L, records[0].updatedAtMillis)
            assertEquals("second-id", records[1].executionId)
        } finally {
            DiagnosticObserverStatus.clearHistory()
            DiagnosticObserverStatus.configureObservationSettings(
                cap = ShouterRuntimePreferences.DEFAULT_OBSERVATION_CAP,
                delayMillis = ShouterRuntimePreferences.DEFAULT_DIAGNOSTIC_DELAY
            )
        }
    }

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
        DiagnosticObserverStatus.recordCommandExecution(
            "clear-me", "com.openai.chatgpt", "Shouter-ImDeactivating",
            2048, 2L, "RECOGNIZED"
        )
        DiagnosticObserverStatus.clearHistory()

        assertTrue(DiagnosticObserverStatus.observationsSnapshot().isEmpty())
        assertTrue(DiagnosticObserverStatus.commandExecutionsSnapshot().isEmpty())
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
            assertTrue(observation.textPreview!!.length < 12100)
        } finally {
            DiagnosticObserverStatus.clearHistory()
            DiagnosticObserverStatus.configureObservationSettings(cap = 250, delayMillis = ShouterRuntimePreferences.DEFAULT_DIAGNOSTIC_DELAY)
        }
    }
    @Test
    fun duplicateFailureArchiveEntriesAreSuppressedOnlyWithinTwoSeconds() {
        val first = DiagnosticObservation(
            "com.openai.chatgpt", 2048, 0, 10_000L,
            "SEND_NOT_CONFIRMED", textSource = "DELAYED_COMMAND"
        )
        val repeat = first.copy(observedAtMillis = 11_500L)
        val later = first.copy(observedAtMillis = 12_500L)
        val changed = first.copy(outcome = "SEND_FAILED", observedAtMillis = 10_100L)

        assertTrue(isDuplicateFailureDiagnostic(first, repeat))
        assertTrue(!isDuplicateFailureDiagnostic(first, later))
        assertTrue(!isDuplicateFailureDiagnostic(first, changed))
    }

    @Test
    fun chatGptActivationRetriesOnlyWhenComposerInsertionWasNotConfirmed() {
        assertTrue(shouldRetryChatGptActivation("COMPOSER_TEXT_NOT_CONFIRMED"))
        assertTrue(!shouldRetryChatGptActivation("SEND_NOT_CONFIRMED"))
        assertTrue(!shouldRetryChatGptActivation("SEND_ACTION_DISPATCHED"))
    }

    @Test
    fun failureClassifierKeepsDeliveryFailuresButIgnoresNormalRecognition() {
        assertTrue(isFailureDiagnosticOutcome("COMPOSER_TEXT_NOT_CONFIRMED"))
        assertTrue(!isFailureDiagnosticOutcome("SEND_VERIFICATION package=com.openai.chatgpt draftStillPresent=true transcriptMatch=false editors=1"))
        assertTrue(isFailureDiagnosticOutcome("SEND_NOT_CONFIRMED"))
        assertTrue(isFailureDiagnosticOutcome("NO_EDITABLE_COMPOSER"))
        assertTrue(isFailureDiagnosticOutcome("DELAYED_COMMAND_EXECUTION: SEND FAILED"))
        assertTrue(!isFailureDiagnosticOutcome("NO_COMMAND"))
        assertTrue(!isFailureDiagnosticOutcome("REJECTED: malformed command"))
    }

}
