package org.hei.shouter.core

/**
 * Text snapshot supplied by a platform adapter.
 *
 * Owner policy deliberately requires no author-role, source-surface,
 * message-ID, designated-message, capture-completeness, authenticity or
 * integrity classification. The supplied text is passed directly to the
 * platform-neutral command ingress. This remains a contract, not a live
 * GPT Web or ChatGPT Android observer.
 */
data class AssistantMessageTextSnapshot(
    val text: String
)

/** GPT Web adapter result; source identity is bound by this result type. */
class GptWebCommandObservation internal constructor(
    private val snapshot: AssistantMessageTextSnapshot
) {
    fun toTerminalCommandObservation(): TerminalCommandObservation =
        TerminalCommandObservation(
            source = ShouterObservationSource.GPT_WEB,
            assistantMessageText = snapshot.text,
            responseCompletion = TerminalDisposition.NOT_CONFIRMED,
            terminalFinality = TerminalDisposition.NOT_CONFIRMED,
            snapshotComplete = false
        )
}

/** ChatGPT Android adapter result; source identity is bound by this result type. */
class ChatGptAndroidCommandObservation internal constructor(
    private val snapshot: AssistantMessageTextSnapshot
) {
    fun toTerminalCommandObservation(): TerminalCommandObservation =
        TerminalCommandObservation(
            source = ShouterObservationSource.CHATGPT_ANDROID,
            assistantMessageText = snapshot.text,
            responseCompletion = TerminalDisposition.NOT_CONFIRMED,
            terminalFinality = TerminalDisposition.NOT_CONFIRMED,
            snapshotComplete = false
        )
}

/**
 * Contract for a future GPT Web producer. T-002 provides this interface and
 * test fakes only; it does not implement browser observation.
 */
fun interface GptWebCommandObservationAdapter {
    fun adapt(snapshot: AssistantMessageTextSnapshot): GptWebCommandObservation
}

/**
 * Contract for a future ChatGPT Android producer. T-002 provides this
 * interface and test fakes only; it does not implement AccessibilityService
 * observation or interact with the target application.
 */
fun interface ChatGptAndroidCommandObservationAdapter {
    fun adapt(snapshot: AssistantMessageTextSnapshot): ChatGptAndroidCommandObservation
}
