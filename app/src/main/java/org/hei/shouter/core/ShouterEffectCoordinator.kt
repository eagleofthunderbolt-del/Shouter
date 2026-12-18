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

data class ShouterCommandExecution(
    val origin: CommandOrigin,
    val observedAtMillis: Long,
    val eventType: Int,
    val result: ShouterEffectResult
)

enum class NotificationOutcome { POSTED, DENIED, FAILED }
enum class ComposerRequestOutcome { ACCEPTED, SENT, SEND_FAILED, REJECTED, FAILED }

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
    /** Requests the command's guarded text insertion and configured send action. */
    fun requestTextInsertion(text: String): ComposerRequestOutcome
}

/** Optional composer port that can restrict insertion to the app that emitted the command. */
interface ShouterOriginAwareComposerPort : ShouterComposerPort {
    fun requestTextInsertion(text: String, origin: CommandOrigin): ComposerRequestOutcome

    override fun requestTextInsertion(text: String): ComposerRequestOutcome =
        ComposerRequestOutcome.REJECTED
}

sealed interface ShouterEffectResult {
    data object MasterOff : ShouterEffectResult
    data object NoCommand : ShouterEffectResult
    data class CaptureIncomplete(val reason: String) : ShouterEffectResult
    data object CaptureUnavailable : ShouterEffectResult
    data class Rejected(val reason: String) : ShouterEffectResult
    data class ComposerInsertionRequested(val outcome: ComposerRequestOutcome) : ShouterEffectResult
    data class NotificationAttempted(val outcome: NotificationOutcome) : ShouterEffectResult
    data class OwnerNotifiedAndDisabled(
        val notification: NotificationOutcome,
        val masterDisabledPersisted: Boolean
    ) : ShouterEffectResult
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
    fun process(capture: ConversationCapturePort): ShouterEffectResult {
        if (sessionDisabled || !masterEnabledSafely()) return ShouterEffectResult.MasterOff

        val captured = try {
            capture.capture()
        } catch (_: RuntimeException) {
            ConversationCaptureResult.Unavailable
        }

        val complete = when (captured) {
            is ConversationCaptureResult.Complete -> captured.text
            is ConversationCaptureResult.Incomplete ->
                return ShouterEffectResult.CaptureIncomplete(captured.reason)
            ConversationCaptureResult.Unavailable ->
                return ShouterEffectResult.CaptureUnavailable
        }

        // Owner may have switched Shouter OFF while the tree was being read.
        if (!masterEnabledSafely()) return ShouterEffectResult.MasterOff

        return when (val parsed = parser.parse(complete)) {
            CommandParseResult.NoCommand -> ShouterEffectResult.NoCommand
            is CommandParseResult.Rejected -> ShouterEffectResult.Rejected(parsed.reason)
            is CommandParseResult.Recognized -> execute(parsed)
        }
    }

    /** Executes an already parsed event command while preserving its source attribution. */
    @Synchronized
    fun process(envelope: CommandEnvelope): ShouterCommandExecution {
        val result = when {
            sessionDisabled || !masterEnabledSafely() -> ShouterEffectResult.MasterOff
            envelope.command is CommandParseResult.Recognized -> execute(envelope.command, envelope.origin)
            envelope.command is CommandParseResult.Rejected -> ShouterEffectResult.Rejected(envelope.command.reason)
            else -> ShouterEffectResult.NoCommand
        }
        return ShouterCommandExecution(
            origin = envelope.origin,
            observedAtMillis = envelope.observedAtMillis,
            eventType = envelope.eventType,
            result = result
        )
    }

    private fun execute(command: CommandParseResult.Recognized, origin: CommandOrigin? = null): ShouterEffectResult =
        when (command.action) {
            ShouterAction.INSERT_ACTIVATION_TEXT -> {
                val outcome = try {
                    if (origin != null && composer is ShouterOriginAwareComposerPort) {
                        composer.requestTextInsertion(ACTIVATION_TEXT, origin)
                    } else {
                        composer.requestTextInsertion(ACTIVATION_TEXT)
                    }
                } catch (_: RuntimeException) {
                    ComposerRequestOutcome.FAILED
                }
                ShouterEffectResult.ComposerInsertionRequested(outcome)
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
                ShouterEffectResult.OwnerNotifiedAndDisabled(notification, disabled)
            }

            ShouterAction.NOTIFY_BUT_CONTINUE ->
                ShouterEffectResult.NotificationAttempted(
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
