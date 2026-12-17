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
 * Outcome returned by the platform authentication boundary.
 *
 * Only FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION may release the pause. The
 * platform implementation must return it only for the current explicit
 * Resume Shouter attempt after Android system authentication succeeds.
 * Cached, stale, replayed, cancelled, failed or unavailable results must
 * return a non-success outcome.
 */
enum class OwnerClearanceDecision {
    FRESH_SUCCESSFUL_SYSTEM_AUTHENTICATION,
    AUTHENTICATION_FAILED,
    AUTHENTICATION_CANCELLED,
    AUTHENTICATOR_UNAVAILABLE,
    AUTHENTICATION_RESULT_STALE,
    AUTHENTICATION_RESULT_REPLAYED
}

/**
 * Production integration implements this gate using the D2 explicit in-app
 * Resume Shouter flow and Android system authentication. It is called only by
 * resumeAfterExplicitOwnerClearance(), never by command observation.
 *
 * Implementations must consume a one-shot result belonging to the current
 * explicit resume attempt. They must not treat a cached, stale, replayed,
 * failed, cancelled or unavailable result as successful authentication.
 */
fun interface OwnerClearanceGate {
    /** Consume the current attempt's fresh, successful D2 system-authentication result. */
    fun consumeFreshSuccessfulD2Authentication(): OwnerClearanceDecision
}
