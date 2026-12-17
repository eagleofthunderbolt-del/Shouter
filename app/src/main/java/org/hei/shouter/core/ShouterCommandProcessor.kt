package org.hei.shouter.core

/** Result of evaluating one confirmed terminal command. */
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
    fun consumeExplicitOwnerClearance(): Boolean
}
