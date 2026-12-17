package org.hei.shouter.core

/** Pure typed request produced by parsing one Owner-approved command line. */
sealed class ShouterExecutionResult {
    data object NoCommand : ShouterExecutionResult()
    data class ActivationTextRequested(val text: String) : ShouterExecutionResult()
    data class OwnerNotificationRequested(
        val notificationBody: String,
        val turnMasterOffAfterAttempt: Boolean
    ) : ShouterExecutionResult()
}

/**
 * Converts parsed commands into typed local requests only.
 * Notification delivery, master-state persistence and composer mutation belong
 * to separately gated platform integration and are not performed here.
 */
internal class ShouterCommandProcessor {
    private val parser = ShouterCommandParser(
        listOf(
            CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
            CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
            CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
        )
    )

    fun process(response: String): ShouterExecutionResult {
        val parsed = parser.parse(response) as? CommandParseResult.Recognized
            ?: return ShouterExecutionResult.NoCommand

        return when (parsed.action) {
            ShouterAction.INSERT_ACTIVATION_TEXT ->
                ShouterExecutionResult.ActivationTextRequested("Wake up and read")
            ShouterAction.NOTIFY_OWNER ->
                ShouterExecutionResult.OwnerNotificationRequested(
                    notificationBody = requireNotNull(parsed.payload),
                    turnMasterOffAfterAttempt = true
                )
            ShouterAction.NOTIFY_BUT_CONTINUE ->
                ShouterExecutionResult.OwnerNotificationRequested(
                    notificationBody = requireNotNull(parsed.payload),
                    turnMasterOffAfterAttempt = false
                )
        }
    }
}
