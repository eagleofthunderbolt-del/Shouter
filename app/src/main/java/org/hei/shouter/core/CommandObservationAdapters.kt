package org.hei.shouter.core

/**
 * One current text snapshot from a single candidate assistant message.
 *
 * The platform adapter is responsible for establishing that this is one
 * designated assistant-authored message and whether all of that message's
 * currently available text was captured. This snapshot deliberately carries
 * no platform identity: the platform-specific result type supplies it.
 *
 * This is a contract type, not a ChatGPT Web or Android observer.
 */
data class AssistantMessageTextSnapshot(
    val text: String,
    val observationDisposition: ShouterObservationDisposition,
    val messageScope: ShouterMessageScope,
    val textCaptureDisposition: ShouterTextCaptureDisposition
)

/** A GPT Web observation whose source identity cannot be supplied by its caller. */
class GptWebCommandObservation internal constructor(
    private val snapshot: AssistantMessageTextSnapshot
) {
    fun toTerminalCommandObservation(): TerminalCommandObservation =
        snapshot.toTerminalCommandObservation(ShouterObservationSource.GPT_WEB)
}

/** A ChatGPT Android observation whose source identity cannot be supplied by its caller. */
class ChatGptAndroidCommandObservation internal constructor(
    private val snapshot: AssistantMessageTextSnapshot
) {
    fun toTerminalCommandObservation(): TerminalCommandObservation =
        snapshot.toTerminalCommandObservation(ShouterObservationSource.CHATGPT_ANDROID)
}

private fun AssistantMessageTextSnapshot.toTerminalCommandObservation(
    source: ShouterObservationSource
) = TerminalCommandObservation(
    source = source,
    assistantMessageText = text,
    observationDisposition = observationDisposition,
    messageScope = messageScope,
    textCaptureDisposition = textCaptureDisposition
)

/**
 * Contract for a future GPT Web producer.
 *
 * Implementations must not upgrade unknown, mixed, clipped, truncated or
 * ambiguous source evidence to CONFIRMED/FULLY_CAPTURED. The typed result binds
 * the source identity to GPT_WEB. T-002 supplies only this interface and test
 * fakes; it does not implement browser observation.
 */
fun interface GptWebCommandObservationAdapter {
    fun adapt(snapshot: AssistantMessageTextSnapshot): GptWebCommandObservation
}

/**
 * Contract for a future ChatGPT Android producer.
 *
 * Implementations must not upgrade unknown, mixed, clipped, truncated or
 * ambiguous source evidence to CONFIRMED/FULLY_CAPTURED. The typed result binds
 * the source identity to CHATGPT_ANDROID. T-002 supplies only this interface
 * and test fakes; it does not implement AccessibilityService observation or
 * interact with the target application.
 */
fun interface ChatGptAndroidCommandObservationAdapter {
    fun adapt(snapshot: AssistantMessageTextSnapshot): ChatGptAndroidCommandObservation
}
