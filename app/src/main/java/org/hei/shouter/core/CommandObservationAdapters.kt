package org.hei.shouter.core

/**
 * One current text snapshot from a single candidate assistant message.
 *
 * The platform adapter is responsible for establishing that this is one
 * designated assistant-authored message and whether all of that message's
 * currently available text was captured. This snapshot deliberately carries
 * no platform identity: the platform-specific adapter contract supplies it.
 *
 * This is a contract type, not a ChatGPT Web or Android observer.
 */
data class AssistantMessageTextSnapshot(
    val text: String,
    val observationDisposition: ShouterObservationDisposition,
    val messageScope: ShouterMessageScope,
    val textCaptureDisposition: ShouterTextCaptureDisposition
)

/**
 * Contract for a future GPT Web producer.
 *
 * Implementations must not upgrade unknown, mixed, clipped, truncated or
 * ambiguous source evidence to CONFIRMED/FULLY_CAPTURED. T-002 supplies only
 * this interface and test fakes; it does not implement browser observation.
 */
fun interface GptWebCommandObservationAdapter {
    fun adapt(snapshot: AssistantMessageTextSnapshot): TerminalCommandObservation
}

/**
 * Contract for a future ChatGPT Android producer.
 *
 * Implementations must not upgrade unknown, mixed, clipped, truncated or
 * ambiguous source evidence to CONFIRMED/FULLY_CAPTURED. T-002 supplies only
 * this interface and test fakes; it does not implement AccessibilityService
 * observation or interact with the target application.
 */
fun interface ChatGptAndroidCommandObservationAdapter {
    fun adapt(snapshot: AssistantMessageTextSnapshot): TerminalCommandObservation
}
