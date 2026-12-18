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
enum class ComposerRequestOutcome {
    /** Legacy outcome retained for source compatibility; the accessibility adapter does not emit it. */
    SENT,
    /** Android accepted the click/IME action. This is not proof that the chat server accepted the message. */
    SEND_ACTION_DISPATCHED,
    /** Send was clicked, but the originating composer still contains the draft. */
    SEND_NOT_CONFIRMED,
    ROOT_UNAVAILABLE,
    ORIGIN_WINDOW_MISMATCH,
    NO_EDITABLE_COMPOSER,
    AMBIGUOUS_EDITABLE_COMPOSERS,
    COMPOSER_NOT_EMPTY,
    COMPOSER_FOCUS_FAILED,
    INSERTION_FAILED,
    /** Text was inserted, but a fresh accessibility snapshot did not verify it. */
    COMPOSER_TEXT_NOT_CONFIRMED,
    SEND_CONTROL_NOT_FOUND,
    SEND_CONTROL_AMBIGUOUS,
    SEND_FAILED,
    REJECTED,
    FAILED
}

internal fun canReuseComposerDraft(existingText: CharSequence?, requestedText: String): Boolean =
    existingText?.toString() == requestedText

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

    /** Carries the visible command occurrence through retries so identical later commands remain independent. */
    fun requestTextInsertion(text: String, origin: CommandOrigin, occurrenceId: String?): ComposerRequestOutcome =
        requestTextInsertion(text, origin)

    override fun requestTextInsertion(text: String): ComposerRequestOutcome =
        ComposerRequestOutcome.REJECTED
}

sealed interface ShouterEffectResult {
    data object MasterOff : ShouterEffectResult
    data object SessionDisabled : ShouterEffectResult
    data object DuplicateCommand : ShouterEffectResult
    data object NoCommand : ShouterEffectResult
    data class CaptureIncomplete(val reason: String) : ShouterEffectResult
    data object CaptureUnavailable : ShouterEffectResult
    data class Rejected(val reason: String) : ShouterEffectResult
    data class ComposerInsertionRequested(val outcome: ComposerRequestOutcome) : ShouterEffectResult
    data class NotificationAttempted(val outcome: NotificationOutcome) : ShouterEffectResult
    data class NotificationAndComposerRequested(
        val notification: NotificationOutcome,
        val composer: ComposerRequestOutcome
    ) : ShouterEffectResult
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
    private val composer: ShouterComposerPort,
    private val activationText: () -> String = { ACTIVATION_TEXT }
) {
    private var sessionDisabled = false
    private val recentCommandEffects = linkedMapOf<String, Long>()

    @Synchronized
    fun process(capture: ConversationCapturePort): ShouterEffectResult {
        if (sessionDisabled) return ShouterEffectResult.SessionDisabled
        if (!masterEnabledSafely()) return ShouterEffectResult.MasterOff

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
            sessionDisabled -> ShouterEffectResult.SessionDisabled
            !masterEnabledSafely() -> ShouterEffectResult.MasterOff
            envelope.command is CommandParseResult.Recognized -> executeOnce(
                envelope.command, envelope.origin, envelope.observedAtMillis, envelope.occurrenceId
            )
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

    /**
     * Accessibility events and periodic tree scans can report the same still-visible
     * command many times. When ingress supplies an occurrence ID, deduplicate that
     * message occurrence only. Legacy callers without one retain the content-based fallback.
     * Gate failures are checked before this method, so an OFF state never consumes a command.
     */
    private fun executeOnce(
        command: CommandParseResult.Recognized,
        origin: CommandOrigin,
        observedAtMillis: Long,
        occurrenceId: String?
    ): ShouterEffectResult {
        val identity = if (!occurrenceId.isNullOrBlank()) {
            listOf(origin.name, "occurrence", occurrenceId).joinToString("|")
        } else {
            listOf(origin.name, "legacy-content", command.commandToken, command.payload.orEmpty()).joinToString("|")
        }
        val previous = recentCommandEffects[identity]
        if (previous != null && observedAtMillis - previous in 0 until COMMAND_DEDUPE_WINDOW_MILLIS) {
            // Refresh the window while the same command remains visible.
            recentCommandEffects[identity] = observedAtMillis
            return ShouterEffectResult.DuplicateCommand
        }
        val result = execute(command, origin, occurrenceId)
        // Do not consume an activation command until the send is confirmed in the
        // originating UI. Failed targeting, insertion, or send attempts remain retryable.
        val retryUntilSendConfirmed =
            command.action == ShouterAction.INSERT_ACTIVATION_TEXT &&
                result is ShouterEffectResult.ComposerInsertionRequested &&
                result.outcome !in setOf(
                    ComposerRequestOutcome.SENT,
                    ComposerRequestOutcome.SEND_ACTION_DISPATCHED
                )
        if (!retryUntilSendConfirmed) {
            recentCommandEffects[identity] = observedAtMillis
            val cutoff = observedAtMillis - COMMAND_DEDUPE_WINDOW_MILLIS
            recentCommandEffects.entries.removeAll { it.value < cutoff }
            while (recentCommandEffects.size > MAX_RECENT_COMMAND_IDENTITIES) {
                recentCommandEffects.remove(recentCommandEffects.keys.first())
            }
        }
        return result
    }

    private fun execute(
        command: CommandParseResult.Recognized,
        origin: CommandOrigin? = null,
        occurrenceId: String? = null
    ): ShouterEffectResult =
        when (command.action) {
            ShouterAction.INSERT_ACTIVATION_TEXT ->
                ShouterEffectResult.ComposerInsertionRequested(requestActivationText(origin, occurrenceId))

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

            ShouterAction.NOTIFY_BUT_CONTINUE -> {
                // The owner notification, containing the exact command payload, must be
                // posted before Shouter asks the originating AI to continue.
                val notification = postSafely(requireNotNull(command.payload))
                val composerOutcome = requestActivationText(origin, occurrenceId)
                ShouterEffectResult.NotificationAndComposerRequested(notification, composerOutcome)
            }
        }

    private fun requestActivationText(origin: CommandOrigin?, occurrenceId: String?): ComposerRequestOutcome = try {
        val configuredText = activationText()
        if (configuredText.isBlank()) ComposerRequestOutcome.REJECTED
        else if (origin != null && composer is ShouterOriginAwareComposerPort) {
            composer.requestTextInsertion(configuredText, origin, occurrenceId)
        } else {
            composer.requestTextInsertion(configuredText)
        }
    } catch (_: RuntimeException) {
        ComposerRequestOutcome.FAILED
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
        const val COMMAND_DEDUPE_WINDOW_MILLIS = 30_000L
        private const val MAX_RECENT_COMMAND_IDENTITIES = 128
    }
}
