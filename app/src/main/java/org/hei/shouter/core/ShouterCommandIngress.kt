package org.hei.shouter.core

/** Platform identity is fixed by the typed adapter result, not caller metadata. */
enum class ShouterObservationSource {
    GPT_WEB,
    CHATGPT_ANDROID,
    TEST
}

data class TerminalCommandObservation(
    val source: ShouterObservationSource,
    val assistantMessageText: String
)

sealed class ShouterIngressResult {
    data class Processed(
        val source: ShouterObservationSource,
        val result: ShouterExecutionResult
    ) : ShouterIngressResult()

    data class NoCommand(val source: ShouterObservationSource) : ShouterIngressResult()
}

/**
 * Platform-neutral command ingress.
 *
 * The supplied text snapshot is passed directly to the parser. No author-role,
 * source-surface, message-ID, designated-message, capture-completeness,
 * authenticity or integrity checks are performed here.
 */
class ShouterCommandIngress(
    clearanceGate: OwnerClearanceGate
) {
    private val processor = ShouterCommandProcessor(clearanceGate)

    /** Read-only state exposed for deterministic core tests. */
    val isPausedForOwner: Boolean
        get() = processor.isPausedForOwner

    fun accept(observation: TerminalCommandObservation): ShouterIngressResult {
        val result = processor.process(observation.assistantMessageText)
        return if (result == ShouterExecutionResult.NoCommand) {
            ShouterIngressResult.NoCommand(observation.source)
        } else {
            ShouterIngressResult.Processed(observation.source, result)
        }
    }
}

/**
 * Intentionally private to this source file. Platform producers must enter
 * through ShouterCommandIngress.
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
