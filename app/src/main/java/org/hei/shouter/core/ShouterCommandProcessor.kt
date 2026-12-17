package org.hei.shouter.core

/** Result of evaluating one confirmed terminal command. */
sealed class ShouterExecutionResult {
    data object NoCommand : ShouterExecutionResult()
    data class CommandSuppressedWhilePaused(val action: ShouterAction) : ShouterExecutionResult()
    data class ReactivationRequested(val responseText: String) : ShouterExecutionResult()
    data class OwnerNotificationRequested(val pauseSubsequentCommands: Boolean) : ShouterExecutionResult()
}

/** Result of the separate, explicit Owner Resume Shouter operation. */
sealed class ShouterOwnerResumeResult {
    data object NotPaused : ShouterOwnerResumeResult()
    data object AuthenticationRejected : ShouterOwnerResumeResult()
    data object Resumed : ShouterOwnerResumeResult()
}

/**
 * Production integration implements this gate using the D2 explicit in-app
 * Resume Shouter flow and Android system authentication. It is called only by
 * resumeAfterExplicitOwnerClearance(), never by command observation.
 */
fun interface OwnerClearanceGate {
    /** Consume one successful, one-shot authentication result for explicit Owner resume. */
    fun consumeExplicitOwnerClearance(): Boolean
}
