package org.hei.shouter.core

/**
 * Executes the Owner-defined command semantics without performing platform I/O.
 *
 * OwnerNotificationRequested is an explicit delivery request for a future
 * platform adapter. Only an Owner-controlled clearance gate may release a pause.
 */
sealed class ShouterExecutionResult {
    data object NoCommand : ShouterExecutionResult()
    data class CommandSuppressedWhilePaused(val action: ShouterAction) : ShouterExecutionResult()
    data class ReactivationRequested(val responseText: String) : ShouterExecutionResult()
    data class OwnerNotificationRequested(val pauseSubsequentCommands: Boolean) : ShouterExecutionResult()
}

/**
 * Production integration must implement this gate using an explicit,
 * Owner-controlled clearance decision. No timeout or inferred clearance exists.
 */
fun interface OwnerClearanceGate {
    fun hasExplicitOwnerClearance(): Boolean
}

class ShouterCommandProcessor(
    private val clearanceGate: OwnerClearanceGate
) {
    private val parser = ShouterCommandParser(
        listOf(
            CommandDefinition("Shouter-ImDeactivating", ShouterAction.REACTIVATE),
            CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER_ATTENTION),
            CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_OWNER_BROKEN_LOOP)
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
            if (!clearanceGate.hasExplicitOwnerClearance()) {
                return ShouterExecutionResult.CommandSuppressedWhilePaused(parsed.action)
            }
            isPausedForOwner = false
        }

        return when (parsed.action) {
            ShouterAction.REACTIVATE ->
                ShouterExecutionResult.ReactivationRequested("Wake up and read")
            ShouterAction.NOTIFY_OWNER_ATTENTION -> {
                isPausedForOwner = true
                ShouterExecutionResult.OwnerNotificationRequested(
                    pauseSubsequentCommands = true
                )
            }
            ShouterAction.NOTIFY_OWNER_BROKEN_LOOP ->
                ShouterExecutionResult.OwnerNotificationRequested(
                    pauseSubsequentCommands = false
                )
        }
    }
}
