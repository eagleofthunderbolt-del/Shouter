package org.hei.shouter.core

/**
 * Producer evidence required before the platform-neutral command processor is called.
 *
 * This type does not establish evidence itself. A platform adapter must set CONFIRMED
 * only when it has independently established completed generation and terminal finality.
 */
enum class ShouterObservationDisposition {
    CONFIRMED,
    NOT_CONFIRMED,
    AMBIGUOUS
}

enum class ShouterObservationSource {
    GPT_WEB,
    CHATGPT_ANDROID,
    TEST
}

data class TerminalCommandObservation(
    val source: ShouterObservationSource,
    val responseText: String,
    val responseCompletion: ShouterObservationDisposition,
    val terminalFinality: ShouterObservationDisposition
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
 * The processor is file-private and is constructed only here. Platform adapters
 * cannot instantiate it or call its execution method directly; every execution
 * must pass both independent CONFIRMED checks in accept().
 */
class ShouterCommandIngress(
    clearanceGate: OwnerClearanceGate
) {
    private val processor = ShouterCommandProcessor(clearanceGate)

    /** Read-only state exposed for diagnostics; it cannot execute or clear commands. */
    val isPausedForOwner: Boolean
        get() = processor.isPausedForOwner

    fun accept(observation: TerminalCommandObservation): ShouterIngressResult {
        if (
            observation.responseCompletion == ShouterObservationDisposition.AMBIGUOUS ||
            observation.terminalFinality == ShouterObservationDisposition.AMBIGUOUS
        ) {
            return ShouterIngressResult.Ambiguous(observation.source)
        }

        if (
            observation.responseCompletion != ShouterObservationDisposition.CONFIRMED ||
            observation.terminalFinality != ShouterObservationDisposition.CONFIRMED
        ) {
            return ShouterIngressResult.NotConfirmed(observation.source)
        }

        val result = processor.process(observation.responseText)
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
    fun process(response: String): ShouterExecutionResult {
        val parsed = parser.parse(response)
        if (parsed !is CommandParseResult.Recognized) {
            return ShouterExecutionResult.NoCommand
        }

        if (isPausedForOwner) {
            if (!clearanceGate.consumeExplicitOwnerClearance()) {
                return ShouterExecutionResult.CommandSuppressedWhilePaused(parsed.action)
            }
            isPausedForOwner = false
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
