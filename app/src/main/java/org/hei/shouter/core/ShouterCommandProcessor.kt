package org.hei.shouter.core

/** Result of evaluating one confirmed terminal command. */
sealed class ShouterExecutionResult {
    data object NoCommand : ShouterExecutionResult()
    data class CommandSuppressedWhilePaused(val action: ShouterAction) : ShouterExecutionResult()
    data class ReactivationRequested(val responseText: String) : ShouterExecutionResult()
    data class OwnerNotificationRequested(val pauseSubsequentCommands: Boolean) : ShouterExecutionResult()
}

/** Durable Owner-controlled pause contract. */
interface OwnerPauseStore {
    fun isPausedForOwner(): Boolean
    fun setPausedForOwner(paused: Boolean)
    fun consumeExplicitOwnerClearance(): Boolean
}
