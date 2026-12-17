package org.hei.shouter.core

/**
 * Platform-neutral capture result. Incomplete trees must never reach the parser.
 * Snapshot text is transient input and is not retained by this coordinator.
 */
sealed interface ConversationCaptureResult {
    data class Complete(val text: String) : ConversationCaptureResult
    data class Incomplete(val reason: String) : ConversationCaptureResult
    data object Unavailable : ConversationCaptureResult
}

enum class NotificationOutcome { POSTED, DENIED, FAILED }
enum class ComposerRequestOutcome { ACCEPTED, REJECTED, FAILED }

interface ShouterMasterPort {
    fun isEnabled(): Boolean
    /** Returns true only when OFF was durably persisted and verified. */
    fun disable(): Boolean
}

fun interface ConversationCapturePort {
    fun capture(): ConversationCaptureResult
}

fun interface ShouterNotificationPort {
    fun post(payload: String): NotificationOutcome
}

fun interface ShouterComposerPort {
    /** Requests text insertion only. Implementations must not submit/send. */
    fun requestTextInsertion(text: String): ComposerRequestOutcome
}

sealed interface ShouterExecutionResult {
    data object MasterOff : ShouterExecutionResult
    data object NoCommand : ShouterExecutionResult
    data class CaptureIncomplete(val reason: String) : ShouterExecutionResult
    data object CaptureUnavailable : ShouterExecutionResult
    data class Rejected(val reason: String) : ShouterExecutionResult
    data class ComposerInsertionRequested(val outcome: ComposerRequestOutcome) : ShouterExecutionResult
    data class NotificationAttempted(val outcome: NotificationOutcome) : ShouterExecutionResult
    data class OwnerNotifiedAndDisabled(
        val notification: NotificationOutcome,
        val masterDisabledPersisted: Boolean
    ) : ShouterExecutionResult
}

/**
 * Coordinates parsed commands without depending on Android APIs.
 *
 * The master gate runs before capture and again before effects. The capture
 * adapter must report incomplete whenever its tree or text limits are reached.
 */
class ShouterEffectCoordinator(
    private val parser: ShouterCommandParser,
    private val master: ShouterMasterPort,
    private val notifications: ShouterNotificationPort,
    private val composer: ShouterComposerPort
) {
    private var sessionDisabled = false

    @Synchronized
    fun process(capture: ConversationCapturePort): ShouterExecutionResult {
        if (sessionDisabled || !masterEnabledSafely()) return ShouterExecutionResult.MasterOff

        val captured = try {
            capture.capture()
        } catch (_: RuntimeException) {
            ConversationCaptureResult.Unavailable
        }

        val complete = when (captured) {
            is ConversationCaptureResult.Complete -> captured.text
            is ConversationCaptureResult.Incomplete ->
                return ShouterExecutionResult.CaptureIncomplete(captured.reason)
            ConversationCaptureResult.Unavailable ->
                return ShouterExecutionResult.CaptureUnavailable
        }

        // Owner may have switched Shouter OFF while the tree was being read.
        if (!masterEnabledSafely()) return ShouterExecutionResult.MasterOff

        return when (val parsed = parser.parse(complete)) {
            CommandParseResult.NoCommand -> ShouterExecutionResult.NoCommand
            is CommandParseResult.Rejected -> ShouterExecutionResult.Rejected(parsed.reason)
            is CommandParseResult.Recognized -> execute(parsed)
        }
    }

    private fun execute(command: CommandParseResult.Recognized): ShouterExecutionResult =
        when (command.action) {
            ShouterAction.INSERT_ACTIVATION_TEXT -> {
                val outcome = try {
                    composer.requestTextInsertion(ACTIVATION_TEXT)
                } catch (_: RuntimeException) {
                    ComposerRequestOutcome.FAILED
                }
                ShouterExecutionResult.ComposerInsertionRequested(outcome)
            }

            ShouterAction.NOTIFY_OWNER -> {
                val notification = postSafely(requireNotNull(command.payload))
                // Disable is attempted after every terminal notification outcome,
                // including a thrown notification-port exception.
                val disabled = try {
                    master.disable()
                } catch (_: RuntimeException) {
                    false
                }
                // Even if persistence fails, this coordinator must not capture
                // or execute another command during the current service session.
                sessionDisabled = true
                ShouterExecutionResult.OwnerNotifiedAndDisabled(notification, disabled)
            }

            ShouterAction.NOTIFY_BUT_CONTINUE ->
                ShouterExecutionResult.NotificationAttempted(
                    postSafely(requireNotNull(command.payload))
                )
        }

    private fun postSafely(payload: String): NotificationOutcome = try {
        notifications.post(payload)
    } catch (_: RuntimeException) {
        NotificationOutcome.FAILED
    }

    private fun masterEnabledSafely(): Boolean = try {
        master.isEnabled()
    } catch (_: RuntimeException) {
        false
    }

    companion object {
        const val ACTIVATION_TEXT = "Wake up and read"
    }
}
