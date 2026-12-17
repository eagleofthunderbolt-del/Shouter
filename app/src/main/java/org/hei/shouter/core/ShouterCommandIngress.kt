package org.hei.shouter.core

/**
 * Evidence about the text snapshot presented to command recognition.
 *
 * CONFIRMED describes observation provenance and capture only. It MUST NOT be
 * interpreted as proof that ChatGPT generation or the whole response has ended.
 */
enum class ShouterObservationDisposition {
    CONFIRMED,
    NOT_CONFIRMED,
    AMBIGUOUS
}

/** Identity of the platform surface that produced the observed text. */
enum class ShouterObservationSource {
    GPT_WEB,
    CHATGPT_ANDROID,
    TEST,
    UNKNOWN
}

/** The text must come from one designated assistant-authored ChatGPT message. */
enum class ShouterMessageScope {
    DESIGNATED_ASSISTANT_MESSAGE,
    USER_OR_MIXED_OR_UNKNOWN
}

/**
 * Whether all text available from the designated message in this snapshot was
 * captured. FULLY_CAPTURED is not a response-completion or generation-finality claim.
 */
enum class ShouterTextCaptureDisposition {
    FULLY_CAPTURED,
    CLIPPED_OR_TRUNCATED,
    AMBIGUOUS
}

data class TerminalCommandObservation(
    val source: ShouterObservationSource,
    val assistantMessageText: String,
    val observationDisposition: ShouterObservationDisposition,
    val messageScope: ShouterMessageScope,
    val textCaptureDisposition: ShouterTextCaptureDisposition
)

sealed class ShouterIngressResult {
    data class Processed(
        val source: ShouterObservationSource,
        val result: ShouterExecutionResult
    ) : ShouterIngressResult()

    data class NotConfirmed(val source: ShouterObservationSource) : ShouterIngressResult()
    data class Ambiguous(val source: ShouterObservationSource) : ShouterIngressResult()
    data class NoCommand(val source: ShouterObservationSource) : ShouterIngressResult()
}

/**
 * The only production command-execution entry point.
 *
 * The processor is file-private and is constructed only here. Platform producers
 * must identify the intended ChatGPT surface, isolate one assistant-authored message,
 * and report whether that message text snapshot was fully captured. No generation
 * completion or whole-response-finality evidence is required or consumed here.
 */
class ShouterCommandIngress(
    clearanceGate: OwnerClearanceGate
) {
    private val processor = ShouterCommandProcessor(clearanceGate)

    /** Read-only state exposed for diagnostics; it cannot execute or clear commands. */
    val isPausedForOwner: Boolean
        get() = processor.isPausedForOwner

    /**
     * Complete the separate Owner-initiated Resume Shouter action.
     *
     * The platform UI must call this only from the explicit Resume Shouter flow;
     * the clearance gate must return FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION only for the current explicit resume attempt after successful D2 system authentication.
     * Observing another command can never trigger or consume Owner clearance.
     */
    fun resumeAfterExplicitOwnerClearance(): ShouterOwnerResumeResult =
        processor.resumeAfterExplicitOwnerClearance()

    fun accept(observation: TerminalCommandObservation): ShouterIngressResult {
        if (
            observation.observationDisposition == ShouterObservationDisposition.AMBIGUOUS ||
            observation.messageScope == ShouterMessageScope.USER_OR_MIXED_OR_UNKNOWN ||
            observation.textCaptureDisposition == ShouterTextCaptureDisposition.AMBIGUOUS
        ) {
            return ShouterIngressResult.Ambiguous(observation.source)
        }

        if (
            observation.observationDisposition != ShouterObservationDisposition.CONFIRMED ||
            observation.source == ShouterObservationSource.UNKNOWN ||
            observation.messageScope != ShouterMessageScope.DESIGNATED_ASSISTANT_MESSAGE ||
            observation.textCaptureDisposition != ShouterTextCaptureDisposition.FULLY_CAPTURED
        ) {
            return ShouterIngressResult.NotConfirmed(observation.source)
        }

        val result = processor.process(observation.assistantMessageText)
        return if (result == ShouterExecutionResult.NoCommand) {
            ShouterIngressResult.NoCommand(observation.source)
        } else {
            ShouterIngressResult.Processed(observation.source, result)
        }
    }
}

/**
 * Intentionally private to this source file. Do not move execution behind a
 * public/internal API: platform producers must enter through ShouterCommandIngress.
 */
private class ShouterCommandProcessor(
    private val clearanceGate: OwnerClearanceGate
) {
    private val parser = ShouterCommandParser(
        listOf(
            CommandDefinition("Shouter-ImDeactivating", ShouterAction.REACTIVATE),
            CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER_PAUSE),
            CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_OWNER_CONTINUE)
        )
    )

    var isPausedForOwner: Boolean = false
        private set

    @Synchronized
    fun resumeAfterExplicitOwnerClearance(): ShouterOwnerResumeResult {
        if (!isPausedForOwner) return ShouterOwnerResumeResult.NotPaused
        if (clearanceGate.consumeFreshSuccessfulD2Authentication() !=
            OwnerClearanceDecision.FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION
        ) {
            return ShouterOwnerResumeResult.AuthenticationRejected
        }
        isPausedForOwner = false
        return ShouterOwnerResumeResult.Resumed
    }

    @Synchronized
    fun process(response: String): ShouterExecutionResult {
        val parsed = parser.parse(response)
        if (parsed !is CommandParseResult.Recognized) {
            return ShouterExecutionResult.NoCommand
        }

        if (isPausedForOwner) {
            return ShouterExecutionResult.CommandSuppressedWhilePaused(parsed.action)
        }

        return when (parsed.action) {
            ShouterAction.REACTIVATE ->
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ShouterAction.NOTIFY_OWNER_PAUSE -> {
                isPausedForOwner = true
                ShouterExecutionResult.OwnerNotificationRequested(
                    pauseSubsequentCommands = true
                )
            }
            ShouterAction.NOTIFY_OWNER_CONTINUE ->
                ShouterExecutionResult.OwnerNotificationRequested(
                    pauseSubsequentCommands = false
                )
        }
    }
}
