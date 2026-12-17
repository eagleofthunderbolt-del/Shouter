package org.hei.shouter.core

/**
 * Coordinates command effects without depending on Android APIs.
 * Callers must provide a complete conversation snapshot. Incomplete captures
 * are rejected before parsing so truncation can never activate a command.
 */
class ShouterCommandCoordinator(
    private val parser: ShouterCommandParser,
    private val effects: Effects
) {
    fun process(snapshot: BoundedSnapshotBuilder.SnapshotCapture): ProcessingResult {
        if (!snapshot.complete) {
            return ProcessingResult.IgnoredIncomplete(snapshot.incompleteReason)
        }

        val parsed = parser.parse(snapshot.text)
        if (parsed !is CommandParseResult.Recognized) {
            return ProcessingResult.Parsed(parsed)
        }

        return when (parsed.action) {
            ShouterAction.INSERT_ACTIVATION_TEXT -> {
                val result = runCatching { effects.requestComposerText(ACTIVATION_TEXT) }
                ProcessingResult.EffectAttempted(parsed, result.isSuccess)
            }
            ShouterAction.NOTIFY_BUT_CONTINUE -> {
                val result = runCatching { effects.notifyOwner(parsed.payload!!) }
                ProcessingResult.NotificationAttempted(parsed, result.getOrNull(), result.isFailure)
            }
            ShouterAction.NOTIFY_OWNER -> {
                val notification = runCatching { effects.notifyOwner(parsed.payload!!) }
                // Owner notification is one-shot: always attempt to turn master OFF,
                // regardless of the notification outcome or a thrown adapter exception.
                val disabled = runCatching { effects.setMasterEnabled(false) }
                ProcessingResult.OwnerNotified(
                    parsed = parsed,
                    notificationResult = notification.getOrNull(),
                    notificationThrew = notification.isFailure,
                    masterDisableSucceeded = disabled.isSuccess
                )
            }
        }
    }

    interface Effects {
        fun requestComposerText(text: String)
        fun notifyOwner(payload: String): NotificationResult
        fun setMasterEnabled(enabled: Boolean)
    }

    enum class NotificationResult { POSTED, DENIED, FAILED }

    sealed class ProcessingResult {
        data class IgnoredIncomplete(val reason: String?) : ProcessingResult()
        data class Parsed(val result: CommandParseResult) : ProcessingResult()
        data class EffectAttempted(
            val command: CommandParseResult.Recognized,
            val succeeded: Boolean
        ) : ProcessingResult()
        data class NotificationAttempted(
            val command: CommandParseResult.Recognized,
            val result: NotificationResult?,
            val threw: Boolean
        ) : ProcessingResult()
        data class OwnerNotified(
            val parsed: CommandParseResult.Recognized,
            val notificationResult: NotificationResult?,
            val notificationThrew: Boolean,
            val masterDisableSucceeded: Boolean
        ) : ProcessingResult()
    }

    companion object {
        const val ACTIVATION_TEXT = "Wake up and read"
    }
}
